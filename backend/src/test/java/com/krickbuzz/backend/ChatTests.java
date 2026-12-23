package com.krickbuzz.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(LocalModeration.class)
class ChatTests {
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired LocalModeration.Stub stub;
    @Autowired AuthService auth;
    @Autowired ChatStore store;
    @Autowired MatchService matches;
    @Autowired TransactionTemplate transactions;

    private final String red = "chat-" + UUID.randomUUID();
    private final String blue = red + "-blue";
    private final String email = red + "@example.invalid";
    private final HttpClient http = HttpClient.newHttpClient();
    private AuthService.Result fan;

    @BeforeEach
    void fixtures() {
        jdbc.update("INSERT INTO matches VALUES (?, 'A', 'B'), (?, 'C', 'D')", red, blue);
        fan = auth.signup(email, UUID.randomUUID().toString(), "Fan");
        stub.calls.set(0);
    }

    @AfterEach
    void cleanup() {
        http.close();
        transactions.executeWithoutResult(tx -> {
            jdbc.update("DELETE FROM chat_messages WHERE match_id IN (?, ?)", red, blue);
            jdbc.update("DELETE FROM balls WHERE match_id IN (?, ?)", red, blue);
            jdbc.update("DELETE FROM matches WHERE id IN (?, ?)", red, blue);
            jdbc.update("DELETE FROM users WHERE email IN (?, ?, ?)", email, "admin-" + email, "other-" + email);
        });
    }

    @Test
    void onlyFansMayPostAndInvalidRequestsNeverReachProvider() throws Exception {
        String valid = body("Nice shot");
        assertThat(post(red, valid, null).statusCode()).isEqualTo(401);
        assertThat(post(red, valid, UUID.randomUUID().toString()).statusCode()).isEqualTo(401);
        String password = UUID.randomUUID().toString();
        auth.bootstrapAdmin("admin-" + email, password);
        String admin = auth.login("admin-" + email, password).token();
        assertThat(post(red, valid, admin).statusCode()).isEqualTo(403);
        assertThat(post(red + "-missing", valid, fan.token()).statusCode()).isEqualTo(404);
        history(red + "-missing", "", 404);
        for (String bad : List.of(body(""), body(" \t\n\u00a0"), body("x".repeat(501)), "{\"text\":1}",
                "{\"text\":\"x\",\"user_id\":\"other\"}")) {
            assertThat(post(red, bad, fan.token()).statusCode()).isEqualTo(400);
        }
        assertThat(post(red, valid, fan.token()).statusCode()).isEqualTo(429);
        for (String bad : List.of("{}", "null", "{", "{\"text\":\"x\",\"text\":\"y\"}")) {
            assertThat(post(blue, bad, fan.token()).statusCode()).isEqualTo(400);
        }
        assertThat(post(blue, body("x".repeat(8200)), fan.token()).statusCode()).isEqualTo(413);
        assertThat(stub.calls.get()).isZero();
        assertThat(history(red, "", 200).isEmpty()).isTrue();
    }

    @Test
    void acceptedMessagesPersistAndHistoryIsBoundedOrderedAndMatchScoped() throws Exception {
        var first = send(red, "  Nice shot  ", 201);
        assertThat(first.propertyNames()).containsExactlyInAnyOrder(
                "type", "id", "match_id", "user_id", "name", "text", "created_at");
        assertThat(first.get("text").asString()).isEqualTo("Nice shot");
        assertThat(first.get("user_id").asString()).isEqualTo(fan.user().id().toString());
        assertThat(first.get("name").asString()).isEqualTo("Fan");
        assertThat(first.get("match_id").asString()).isEqualTo(red);
        Instant created = Instant.parse(first.get("created_at").asString());
        var persisted = jdbc.queryForMap("""
                SELECT * FROM chat_messages WHERE id = ? AND match_id = ? AND user_id = ?
                """, first.get("id").asLong(), red, fan.user().id());
        assertThat(persisted.get("text")).isEqualTo("Nice shot");
        assertThat(((java.sql.Timestamp) persisted.get("created_at")).toInstant()).isEqualTo(created);
        var second = send(red, "🏏".repeat(500), 201);
        var third = send(red, "How many overs?", 201);
        assertThat(history(red, "?limit=2", 200)).isEqualTo(json.valueToTree(List.of(second, third)));
        assertThat(history(blue, "", 200).isEmpty()).isTrue();
        history(red, "?limit=0", 400);
        history(red, "?limit=101", 400);
        jdbc.update("""
                INSERT INTO chat_messages (match_id, user_id, text)
                SELECT ?, ?, 'fixture ' || n FROM generate_series(1,105) n
                """, red, fan.user().id());
        assertThat(history(red, "", 200).size()).isEqualTo(50);
        assertThat(history(red, "?limit=100", 200).size()).isEqualTo(100);
    }

    @Test
    void missingKeyAndProviderFaultsFailClosedAndConsumeQuota() throws Exception {
        var disabled = new OpenAiModerationProvider(json, "", stub.endpoint(), Duration.ofSeconds(1));
        try {
            assertThat(disabled.moderate("sample")).isEqualTo(ModerationProvider.Decision.UNAVAILABLE);
        } finally {
            disabled.shutdown();
        }
        assertThat(stub.calls.get()).isZero();
        for (String trouble : List.of("malformed", "invalid JSON", "empty result", "provider error", "timeout")) {
            send(red, trouble, 503);
        }
        send(red, "New request", 429);
        assertThat(stub.calls.get()).isEqualTo(5);
        assertThat(history(red, "", 200).isEmpty()).isTrue();
    }

    @Test
    void rollingWindowReleasesOnlyExpiredSlotsAndCountsBlockedAttempts() throws Exception {
        for (int i = 0; i < 5; i++) send(red, "abusive fixture", 422);
        send(red, "Good shot", 429);
        assertThat(history(red, "", 200).isEmpty()).isTrue();
        jdbc.update("""
                UPDATE chat_rate_limits SET attempts[1] = clock_timestamp() - INTERVAL '11 seconds'
                WHERE match_id = ? AND user_id = ?
                """, red, fan.user().id());
        send(red, "One slot free", 201);
        send(red, "Still full", 429);
        assertThat(stub.calls.get()).isEqualTo(6);
    }

    @Test
    void concurrentBurstAdmitsExactlyFiveAndOtherFansAndMatchesAreIndependent() throws Exception {
        var other = auth.signup("other-" + email, UUID.randomUUID().toString(), "Other fan");
        var ready = new CountDownLatch(12);
        var start = new CountDownLatch(1);
        var statuses = new ArrayList<Integer>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                String payload = body("Shot " + i);
                tasks.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) throw new AssertionError("Start timed out");
                    return post(red, payload, fan.token()).statusCode();
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (var task : tasks) statuses.add(task.get(15, TimeUnit.SECONDS));
        }
        assertThat(statuses).containsOnly(201, 429);
        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(5);
        assertThat(stub.calls.get()).isEqualTo(5);
        assertThat(history(red, "", 200).size()).isEqualTo(5);
        assertThat(post(red, body("Other fan"), other.token()).statusCode()).isEqualTo(201);
        send(blue, "Different match", 201);
    }

    @Test
    void broadcastsOnlyCommittedCleanChatToThisMatchAndPreservesBallOrdering() throws Exception {
        var dot = new Delivery(0, 0, 0, false);
        matches.append(red, dot);
        matches.append(blue, dot);
        try (var one = new Subscriber(red); var two = new Subscriber(red); var other = new Subscriber(blue)) {
            one.expectBall(1);
            two.expectBall(1);
            other.expectBall(1);
            send(red, "abusive fixture", 422);
            send(red, "provider error", 503);
            transactions.executeWithoutResult(tx -> {
                store.save(red, fan.user().id(), "rolled back");
                tx.setRollbackOnly();
            });
            assertThat(history(red, "", 200).isEmpty()).isTrue();
            var accepted = send(red, "Nice boundary", 201);
            assertThat(accepted.get("type").asString()).isEqualTo("chat");
            assertThat(accepted.has("seq")).isFalse();
            assertThat(one.next()).isEqualTo(accepted);
            assertThat(two.next()).isEqualTo(accepted);
            assertThat(history(red, "", 200).get(0)).isEqualTo(accepted);
            matches.append(red, dot);
            matches.append(blue, dot);
            one.expectBall(2);
            two.expectBall(2);
            other.expectBall(2);
            try (var resumed = new Subscriber(red)) {
                resumed.expectBall(1);
                resumed.expectBall(2);
                matches.append(red, dot);
                resumed.expectBall(3);
            }
        }
    }

    private String body(String text) {
        return json.writeValueAsString(Map.of("text", text));
    }

    private HttpRequest.Builder request(String match, String suffix) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/matches/" + match + "/chat" + suffix))
                .timeout(Duration.ofSeconds(12));
    }

    private HttpResponse<String> post(String match, String body, String token) throws Exception {
        var req = request(match, "").header("Content-Type", "application/json");
        if (token != null) req.header("Authorization", "Bearer " + token);
        return http.send(req.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode send(String match, String text, int status) throws Exception {
        var response = post(match, body(text), fan.token());
        assertThat(response.statusCode()).as("POST chat").isEqualTo(status);
        return json.readTree(response.body());
    }

    private JsonNode history(String match, String suffix, int status) throws Exception {
        var response = http.send(request(match, suffix).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("GET chat").isEqualTo(status);
        return status == 200 ? json.readTree(response.body()).get("messages") : null;
    }

    private final class Subscriber implements WebSocket.Listener, AutoCloseable {
        private final LinkedBlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();
        private final StringBuilder buffer = new StringBuilder();
        private final WebSocket socket;

        Subscriber(String match) throws Exception {
            var uri = URI.create("ws://127.0.0.1:" + port + "/ws?matchId=" + match + "&since=0");
            socket = http.newWebSocketBuilder().buildAsync(uri, this).get(10, TimeUnit.SECONDS);
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence text, boolean last) {
            buffer.append(text);
            if (last) {
                frames.add(json.readTree(buffer.toString()));
                buffer.setLength(0);
            }
            ws.request(1);
            return null;
        }

        JsonNode next() throws InterruptedException {
            var frame = frames.poll(5, TimeUnit.SECONDS);
            assertThat(frame).isNotNull();
            return frame;
        }

        void expectBall(int seq) throws InterruptedException {
            var ball = next();
            assertThat(ball.get("type").asString()).isEqualTo("ball");
            assertThat(ball.get("seq").asLong()).isEqualTo(seq);
        }

        @Override
        public void close() {
            socket.abort();
        }
    }
}
