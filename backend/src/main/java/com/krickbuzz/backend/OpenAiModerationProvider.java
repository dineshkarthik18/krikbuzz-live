package com.krickbuzz.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@Component
final class OpenAiModerationProvider implements ModerationProvider {
    private final ObjectMapper json;
    private final ObjectReader responseReader;
    private final HttpClient client;
    private final URI endpoint;
    private final Duration timeout;
    private final String key;

    @Autowired
    OpenAiModerationProvider(ObjectMapper json, @Value("${OPENAI_API_KEY:}") String key) {
        this(json, key, URI.create("https://api.openai.com/v1/moderations"), Duration.ofSeconds(3));
    }

    // Only tests supply a different endpoint, with a generated test credential.
    OpenAiModerationProvider(ObjectMapper json, String key, URI endpoint, Duration timeout) {
        this.json = json;
        this.key = key;
        this.endpoint = endpoint;
        this.timeout = timeout;
        this.client = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.responseReader = json.readerFor(JsonNode.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    @Override
    public Decision moderate(String text) {
        if (key.isBlank()) return Decision.UNAVAILABLE;
        try {
            var body = json.writeValueAsBytes(Map.of("model", "omni-moderation-latest", "input", text));
            var request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + key)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            var call = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
            HttpResponse<byte[]> response;
            try {
                // Bound the full exchange, including a stalled response body.
                response = call.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } finally {
                if (!call.isDone()) call.cancel(true);
            }
            if (response.statusCode() != 200) return Decision.UNAVAILABLE;
            JsonNode data = responseReader.readValue(response.body());
            var results = data.path("results");
            if (data.has("error") || !results.isArray() || results.size() != 1) return Decision.UNAVAILABLE;
            var flag = results.get(0).path("flagged");
            if (!flag.isBoolean()) return Decision.UNAVAILABLE;
            return flag.asBoolean() ? Decision.BLOCK : Decision.ALLOW;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Decision.UNAVAILABLE;
        } catch (ExecutionException | TimeoutException | RuntimeException failure) {
            // Never send provider errors, credentials or submitted text to the client or logs.
            return Decision.UNAVAILABLE;
        }
    }

    @PreDestroy
    void shutdown() {
        client.shutdownNow();
    }
}
