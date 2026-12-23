package com.krickbuzz.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@Component
final class OpenAiGenerationProvider implements GenerationProvider {
    private static final String INSTRUCTIONS = """
            Write concise cricket commentary from the supplied facts. Return only JSON of the form
            {"lines":[{"seq":integer,"line":"sentence"}]} with one line for each input seq.
            Keep each fact intact, including all numbers, their roles and their order. Vary the phrasing
            using only these optional substitutions: 'scores' to 'adds' or 'collects', 'leads with'
            to 'is on top with', 'The score is' to 'The total is', 'The run rate is' to
            'The scoring rate is', 'Dot ball for' to 'No run for', 'A wicket falls' to 'Wicket down'.
            You may end the line with ! instead of a period. No other changes or additions.
            """;

    private final ObjectMapper json;
    private final ObjectReader reader;
    private final AiSettings settings;
    private final URI endpoint;
    private final Duration timeout;
    private final HttpClient client;

    @Autowired
    OpenAiGenerationProvider(ObjectMapper json, AiSettings settings) {
        this(json, settings, URI.create("https://api.openai.com/v1/responses"), Duration.ofSeconds(6));
    }

    OpenAiGenerationProvider(ObjectMapper json, AiSettings settings, URI endpoint, Duration timeout) {
        this.json = json;
        this.settings = settings;
        this.endpoint = endpoint;
        this.timeout = timeout;
        this.reader = json.readerFor(JsonNode.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        this.client = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    @Override
    public List<Line> generate(List<Fact> facts) {
        if (!settings.enabled()) throw new Failure("disabled");
        if (facts.isEmpty() || facts.size() > 4) throw new Failure("invalid_batch");
        try {
            byte[] body = json.writeValueAsBytes(Map.of(
                    "model", settings.model, "store", false, "instructions", INSTRUCTIONS,
                    "input", json.writeValueAsString(facts), "max_output_tokens", 384,
                    "text", Map.of("format", Map.of("type", "json_object"))));
            if (body.length > 3072) throw new Failure("invalid_batch");
            var request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                    .header("Authorization", "Bearer " + settings.key)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            var call = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
            try {
                var response = call.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                if (response.statusCode() != 200) throw new Failure("provider_error");
                return parse(response.body());
            } finally {
                if (!call.isDone()) call.cancel(true);
            }
        } catch (TimeoutException timeout) {
            throw new Failure("timeout");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Failure("interrupted");
        } catch (ExecutionException failure) {
            throw new Failure(failure.getCause() instanceof java.net.http.HttpTimeoutException
                    ? "timeout" : "provider_error");
        } catch (Failure failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw new Failure("invalid_output");
        }
    }

    private List<Line> parse(byte[] body) {
        JsonNode response = reader.readValue(body);
        var output = response.path("output");
        if (!"completed".equals(response.path("status").asString()) || response.hasNonNull("error")
                || !output.isArray() || output.size() != 1
                || !"message".equals(output.get(0).path("type").asString())) throw new Failure("invalid_output");
        var content = output.get(0).path("content");
        if (!content.isArray() || content.size() != 1
                || !"output_text".equals(content.get(0).path("type").asString())
                || !content.get(0).path("text").isString()) throw new Failure("invalid_output");
        JsonNode result = reader.readValue(content.get(0).get("text").asString());
        var lines = result.path("lines");
        if (result.size() != 1 || !lines.isArray() || lines.size() > 4) throw new Failure("invalid_output");
        var decoded = new ArrayList<Line>();
        for (var item : lines) {
            var seq = item.path("seq");
            if (item.size() != 2 || (!seq.isInt() && !seq.isLong()) || !item.path("line").isString()) {
                throw new Failure("invalid_output");
            }
            decoded.add(new Line(seq.asLong(), item.get("line").asString()));
        }
        return decoded;
    }

    @PreDestroy
    void shutdown() {
        client.shutdownNow();
    }
}
