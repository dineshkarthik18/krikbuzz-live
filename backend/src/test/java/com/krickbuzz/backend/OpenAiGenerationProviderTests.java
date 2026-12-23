package com.krickbuzz.backend;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.krickbuzz.backend.GenerationProvider.Fact;
import com.krickbuzz.backend.GenerationProvider.Failure;
import com.krickbuzz.backend.GenerationProvider.Line;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAiGenerationProviderTests {
    private final JsonMapper json = JsonMapper.builder().build();
    private final AiSettings settings = new AiSettings(UUID.randomUUID().toString(), "local-model", true, true, 5);
    private final List<Fact> facts = List.of(new Fact(123, "Batter 1 scores 4 runs."));
    private final AtomicReference<JsonNode> received = new AtomicReference<>();
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile String response;
    private HttpServer server;
    private OpenAiGenerationProvider adapter;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                if (!"POST".equals(exchange.getRequestMethod())
                        || !("Bearer " + settings.key).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                received.set(json.readTree(exchange.getRequestBody()));
                if (response == null) {
                    exchange.sendResponseHeaders(200, 1024);
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    return;
                }
                byte[] body = response.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/responses");
        adapter = new OpenAiGenerationProvider(json, settings, url, Duration.ofMillis(1500));
    }

    @AfterEach
    void stop() {
        release.countDown();
        adapter.shutdown();
        server.stop(0);
    }

    @Test
    void loopbackAdapterSendsOnlyFactsAndRequiresTypedCompleteJson() {
        response = envelope("{\"lines\":[{\"seq\":123,\"line\":\"Batter 1 adds 4 runs!\"}]}");
        assertThat(adapter.generate(facts)).containsExactly(new Line(123, "Batter 1 adds 4 runs!"));
        var body = received.get();
        assertThat(body.get("model").asString()).isEqualTo("local-model");
        assertThat(body.get("input").asString()).isEqualTo(json.writeValueAsString(facts));
        assertThat(body.get("store").asBoolean()).isFalse();
        assertThat(body.get("max_output_tokens").asInt()).isEqualTo(384);
        assertThat(body.toString().contains(settings.key)).isFalse();
        for (String malformed : List.of("{", "{\"status\":\"incomplete\"}",
                envelope("{\"lines\":[{\"seq\":\"123\",\"line\":\"x\"}]}"),
                envelope("{\"lines\":[],\"lines\":[]}"), envelope("{\"lines\":[]} {}"))) {
            response = malformed;
            assertThatThrownBy(() -> adapter.generate(facts)).isInstanceOf(Failure.class)
                    .hasMessage("invalid_output");
        }
    }

    @Test
    void stalledResponseTimesOutAndOversizeBatchDoesNotReachProvider() {
        Fact f = facts.getFirst();
        assertThatThrownBy(() -> adapter.generate(List.of(f, f, f, f, f)))
                .isInstanceOf(Failure.class).hasMessage("invalid_batch");
        assertThat(received.get()).isNull();
        assertThatThrownBy(() -> adapter.generate(facts)).isInstanceOf(Failure.class).hasMessage("timeout");
        assertThat(received.get()).isNotNull();
    }

    private String envelope(String text) {
        return json.writeValueAsString(Map.of("status", "completed", "output", List.of(
                Map.of("type", "message", "content", List.of(Map.of("type", "output_text", "text", text))))));
    }
}
