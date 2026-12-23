package com.krickbuzz.backend;

import java.util.List;
import java.util.Locale;

import com.krickbuzz.backend.GenerationProvider.Fact;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class MatchQuestions {
    private enum Topic { SCORE, WICKETS, RATE, LEADER }
    private final MatchService matches;
    private final JdbcTemplate jdbc;
    private final ModerationProvider moderation;
    private final GenerationService generation;
    private final AiSettings settings;

    MatchQuestions(MatchService matches, JdbcTemplate jdbc, ModerationProvider moderation,
                   GenerationService generation, AiSettings settings) {
        this.matches = matches;
        this.jdbc = jdbc;
        this.moderation = moderation;
        this.generation = generation;
        this.settings = settings;
    }

    String answer(String matchId, String question) {
        var topic = classify(question);
        var decision = moderation.moderate(question);
        if (decision == ModerationProvider.Decision.BLOCK) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Question rejected by moderation");
        }
        if (decision != ModerationProvider.Decision.ALLOW) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Moderation unavailable");
        }
        Scoreboard s = matches.scoreboard(matchId);
        String statement = switch (topic) {
            case SCORE -> "The score is " + s.runs() + "/" + s.wickets() + " after " + s.overs() + " overs.";
            case WICKETS -> s.wickets() + (s.wickets() == 1 ? " wicket has fallen." : " wickets have fallen.");
            case RATE -> s.legalBalls() == 0 ? "The run rate is not defined before the first legal ball."
                    : "The run rate is " + s.runRate().toPlainString() + " runs per over.";
            case LEADER -> leader(s);
        };
        if (!settings.enabled()) return statement;
        // Never place the fan's question, identity, match name or chat in the generation prompt.
        try {
            return generation.generate(List.of(new Fact(s.seq(), statement))).get(s.seq());
        } catch (GenerationProvider.Failure unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Answer generation unavailable");
        }
    }

    private static Topic classify(String text) {
        // Match the entire question. An instruction appended to a valid question is unsupported.
        String q = text.toLowerCase(Locale.ROOT).replace('’', '\'').replaceAll("\\s+", " ")
                .replaceFirst("[?.]$", "").strip();
        if (q.matches("(?:(?:what is|what's|show me) )?(?:the )?(?:current )?score(?: now| so far)?")) {
            return Topic.SCORE;
        }
        if (q.matches("(?:how many )?wickets(?: have fallen| lost| are down| down)?(?: so far)?")) {
            return Topic.WICKETS;
        }
        if (q.matches("(?:(?:what is|what's) )?(?:the )?(?:current )?run rate")) return Topic.RATE;
        if (q.matches("(?:(?:who is|who's) )?(?:the )?(?:current )?(?:top|highest|leading) (?:run )?scorer"
                + "|who (?:has )?scored the most runs")) return Topic.LEADER;
        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
                "Ask about the current innings score, wickets, run rate or top scorer");
    }

    private String leader(Scoreboard s) {
        // Pin the second query to the scoreboard snapshot. Extras never accrue to the striker.
        var rows = jdbc.query("""
                SELECT batter_id, SUM(bat_runs) AS runs FROM balls
                WHERE match_id = ? AND demo_cycle = ? AND innings = ? AND seq <= ?
                GROUP BY batter_id ORDER BY runs DESC, batter_id ASC
                """, (rs, i) -> new Batter(rs.getInt(1), rs.getLong(2)),
                s.matchId(), s.demoCycle(), s.innings(), s.seq());
        long runs = rows.getFirst().runs();
        if (runs == 0) return "No batter has scored yet.";
        var leaders = rows.stream().takeWhile(b -> b.runs() == runs)
                .map(b -> Integer.toString(b.id())).toList();
        String amount = runs + (runs == 1 ? " run" : " runs");
        if (leaders.size() == 1) return "Batter " + leaders.getFirst() + " leads with " + amount + ".";
        return "Batters " + String.join(", ", leaders) + " share the lead with " + amount + " each.";
    }

    private record Batter(int id, long runs) {}
}
