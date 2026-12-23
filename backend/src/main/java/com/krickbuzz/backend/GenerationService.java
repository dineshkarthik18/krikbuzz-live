package com.krickbuzz.backend;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.krickbuzz.backend.GenerationProvider.Fact;
import com.krickbuzz.backend.GenerationProvider.Failure;

@Service
class GenerationService {
    private final AiSettings settings;
    private final GenerationProvider provider;
    private final JdbcTemplate jdbc;

    GenerationService(AiSettings settings, GenerationProvider provider, JdbcTemplate jdbc) {
        this.settings = settings;
        this.provider = provider;
        this.jdbc = jdbc;
    }

    // Call outside the worker's claim/write transactions. Each attempt consumes a
    // reservation before network I/O, even when no response reaches this process.
    Map<Long, String> generate(List<Fact> facts) {
        if (!settings.enabled()) throw new Failure("disabled");
        if (facts.isEmpty() || facts.size() > 4 || facts.stream().map(Fact::seq).distinct().count() != facts.size()) {
            throw new Failure("invalid_batch");
        }
        if (jdbc.update("""
                UPDATE ai_request_usage SET reserved = reserved + 1
                WHERE singleton AND reserved < ?
                """, settings.requestLimit) != 1) throw new Failure("budget_exhausted");

        var result = new HashMap<Long, String>();
        for (var line : provider.generate(facts)) {
            if (line.line() == null || result.putIfAbsent(line.seq(), line.line()) != null) {
                throw new Failure("invalid_output");
            }
        }
        if (result.size() != facts.size()) throw new Failure("invalid_output");
        for (var fact : facts) {
            if (!valid(fact.fact(), result.get(fact.seq()))) throw new Failure("invalid_output");
        }
        return result;
    }

    // Compare the complete statement. Merely checking a set of numbers would
    // accept a swapped score, a changed batter or a made-up dismissal.
    private static boolean valid(String fact, String line) {
        if (line == null || line.length() > 300) return false;
        if (line.endsWith("!")) line = line.substring(0, line.length() - 1) + ".";
        return fact.equals(line.replace(" adds ", " scores ")
                .replace(" collects ", " scores ")
                .replace(" is on top with ", " leads with ")
                .replace("The total is ", "The score is ")
                .replace("The scoring rate is ", "The run rate is ")
                .replace("No run for ", "Dot ball for ")
                .replace("Wicket down", "A wicket falls"));
    }
}
