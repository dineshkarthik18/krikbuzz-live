package com.krickbuzz.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PredictionHttpTests {
    @LocalServerPort int port;
    @Autowired AuthService auth;
    @Autowired MatchService matches;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired ObjectMapper json;

    private static final String FIRST = "{\"innings\":1,\"over\":0,\"bucket\":\"0-5\"}";
    private static final Delivery DOT = new Delivery(0, 0, 0, false);
    private final HttpClient http = HttpClient.newHttpClient();
    private final String match = "prediction-" + UUID.randomUUID();
    private final String email = match + "@example.invalid";
    private AuthService.Result fan;

    @BeforeEach
    void fixture() {
        jdbc.update("INSERT INTO matches VALUES (?, 'A', 'B')", match);
        fan = auth.signup(email, UUID.randomUUID().toString(), "Fan");
    }

    @AfterEach
    void cleanup() {
        http.close();
        jdbc.update("DELETE FROM predictions WHERE match_id = ?", match);
        jdbc.update("DELETE FROM balls WHERE match_id = ?", match);
        jdbc.update("DELETE FROM matches WHERE id = ?", match);
        jdbc.update("DELETE FROM users WHERE email IN (?, ?)", email, "admin-" + email);
    }

    @Test
    void onlyFansCanSubmitStrictRequestsAndDuplicatesConflict() throws Exception {
        post(FIRST, null, 401);
        post(FIRST, UUID.randomUUID().toString(), 401);
        String password = UUID.randomUUID().toString();
        auth.bootstrapAdmin("admin-" + email, password);
        post(FIRST, auth.login("admin-" + email, password).token(), 403);
        for (String bad : List.of("{}", "null", FIRST + " {}", FIRST.replace("0-5", "0-5 "),
                FIRST.replace("0-5", "11"), FIRST.replace("\"0-5\"", "5"),
                FIRST.replace(":0", ":\"0\""), FIRST.replace(":0", ":0.0"),
                FIRST.replace(":0", ":20"), FIRST.replace(":1", ":3"),
                FIRST.replace("}", ",\"demo_cycle\":1}"), FIRST.replace("}", ",\"over\":0}"))) {
            post(bad, fan.token(), 400);
        }
        String second = FIRST.replace(":0", ":1");
        assertThat(post(second, fan.token(), 409).get("detail").asString()).contains("not next");
        assertThat(post(FIRST, fan.token(), 201).get("demo_cycle").asInt()).isOne();
        assertThat(post(FIRST.replace("0-5", "11+"), fan.token(), 409)
                .get("detail").asString()).contains("Duplicate");
        assertThat(jdbc.queryForList("SELECT bucket FROM predictions WHERE match_id = ?", String.class, match))
                .containsExactly("0-5");
        matches.append(match, new Delivery(0, 1, 0, false));
        assertThat(post(FIRST, fan.token(), 409).get("detail").asString()).contains("locked");
        post(second, fan.token(), 201);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void firstIllegalDeliveryAndPredictionSerializeInEitherOrder(boolean predictionFirst) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var waiting = transactions.execute(tx -> {
                if (predictionFirst) matches.predict(match, fan.user().id(), 1, 0, "0-5");
                else matches.append(match, new Delivery(0, 0, 1, false));
                int holder = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                var other = pool.submit(() -> {
                    if (predictionFirst) matches.append(match, new Delivery(0, 1, 0, false));
                    else assertThat(post(FIRST, fan.token(), 409).get("detail").asString()).contains("locked");
                    return true;
                });
                // Observe PostgreSQL actually blocking the other writer before allowing commit.
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        SELECT EXISTS (SELECT FROM pg_locks WHERE NOT granted
                                       AND ? = ANY(pg_blocking_pids(pid)))
                        """, Boolean.class, holder));
                return other;
            });
            assertThat(waiting.get(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(matches.scoreboard(match).legalBalls()).isZero();
        assertThat(matches.scoreboard(match).seq()).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM predictions WHERE match_id = ?", Integer.class, match))
                .isEqualTo(predictionFirst ? 1 : 0);
        assertThat(post(FIRST, fan.token(), 409).get("detail").asString()).contains("locked");
    }

    @Test
    void rollbackIsSilentAndCommitSendsSeparateNoticeAfterClosingBall() throws Exception {
        post(FIRST, fan.token(), 201);
        for (int i = 0; i < 5; i++) matches.append(match, DOT);
        var frames = new LinkedBlockingQueue<JsonNode>();
        var uri = URI.create("ws://127.0.0.1:" + port + "/ws?matchId=" + match + "&since=4");
        var socket = http.newWebSocketBuilder().buildAsync(uri, new WebSocket.Listener() {
            private final StringBuilder buffer = new StringBuilder();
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
        }).get(10, TimeUnit.SECONDS);
        try {
            assertThat(frames.poll(5, TimeUnit.SECONDS).get("seq").asLong()).isEqualTo(5);
            transactions.executeWithoutResult(tx -> {
                matches.append(match, new Delivery(6, 0, 0, false));
                tx.setRollbackOnly();
            });
            assertThat(board().isEmpty()).isTrue();
            matches.append(match, DOT);
            var closing = frames.poll(5, TimeUnit.SECONDS);
            assertThat(closing.get("seq").asLong()).isEqualTo(6);
            assertThat(closing.get("bat_runs").asInt()).isZero();
            assertThat(closing.get("type").asString()).isEqualTo("ball");
            var notice = frames.poll(5, TimeUnit.SECONDS);
            assertThat(notice.propertyNames()).containsExactlyInAnyOrder("type", "match_id", "after_seq");
            assertThat(notice.get("type").asString()).isEqualTo("leaderboard");
            assertThat(notice.get("after_seq").asLong()).isEqualTo(6);
            assertThat(notice.get("match_id").asString()).isEqualTo(match);
            var entry = board().get(0);
            assertThat(entry.propertyNames()).containsExactlyInAnyOrder("user_id", "name", "score");
            assertThat(entry.get("user_id").asString()).isEqualTo(fan.user().id().toString());
            assertThat(entry.get("score").asInt()).isEqualTo(10);
            matches.append(match, DOT);
            assertThat(frames.poll(5, TimeUnit.SECONDS).get("seq").asLong()).isEqualTo(7);
        } finally {
            socket.abort();
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/matches/" + match + path))
                .timeout(Duration.ofSeconds(15));
    }

    private JsonNode post(String body, String token, int status) throws Exception {
        var req = request("/predictions").header("Content-Type", "application/json");
        if (token != null) req.header("Authorization", "Bearer " + token);
        var response = http.send(req.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("POST %s", body).isEqualTo(status);
        return status == 201 || status == 409 ? json.readTree(response.body()) : null;
    }

    private JsonNode board() throws Exception {
        var response = http.send(request("/leaderboard").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body());
    }
}
