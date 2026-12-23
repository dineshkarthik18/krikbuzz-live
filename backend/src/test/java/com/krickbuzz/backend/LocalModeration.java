package com.krickbuzz.backend;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.ObjectMapper;

// Test sources only. The production adapter serializes and validates real HTTP requests
// against this loopback server. No provider credential or external network is needed.
@TestConfiguration(proxyBeanMethods = false)
class LocalModeration {
    @Bean
    Stub moderationStub(ObjectMapper json) throws IOException {
        return new Stub(json);
    }

    @Bean
    @Primary
    ModerationProvider testModeration(ObjectMapper json, Stub stub) {
        return new OpenAiModerationProvider(json, stub.key, stub.endpoint(), Duration.ofMillis(1500));
    }

    static final class Stub implements AutoCloseable {
        private final String key = UUID.randomUUID().toString();
        private final HttpServer server;
        private final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        private final ObjectMapper json;
        final AtomicInteger calls = new AtomicInteger();

        Stub(ObjectMapper json) throws IOException {
            this.json = json;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/v1/moderations", this::respond);
            server.start();
        }

        URI endpoint() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/moderations");
        }

        private void respond(HttpExchange exchange) throws IOException {
            try (exchange) {
                calls.incrementAndGet();
                var request = json.readTree(exchange.getRequestBody());
                if (!"POST".equals(exchange.getRequestMethod())
                        || !("Bearer " + key).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        || !"application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type"))
                        || request.size() != 2 || !request.path("input").isString()
                        || !"omni-moderation-latest".equals(request.path("model").asString())) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                String text = request.get("input").asString();
                String answer = switch (text) {
                    case "abusive fixture" -> "{\"results\":[{\"flagged\":true}]}";
                    case "malformed" -> "{\"results\":[{\"flagged\":\"false\"}]}";
                    case "empty result" -> "{\"results\":[]}";
                    case "invalid JSON" -> "{";
                    default -> "{\"results\":[{\"flagged\":false}]}";
                };
                byte[] body = answer.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(text.equals("provider error") ? 500 : 200, body.length);
                if (text.equals("timeout")) {
                    // Stall after the headers. A timely decision must include the whole body.
                    try {
                        TimeUnit.SECONDS.sleep(4);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                    }
                    return;
                }
                exchange.getResponseBody().write(body);
            }
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
