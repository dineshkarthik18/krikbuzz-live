package com.krickbuzz.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuthTests {
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired AuthService auth;
    @Autowired MatchService matches;

    private final String fixture = "auth-" + UUID.randomUUID();
    private final String email = fixture + "@example.invalid";
    private final String password = UUID.randomUUID().toString();
    private final String simulate = "/api/matches/" + fixture + "/simulate";
    private final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void removeOnlyTestFixtures() {
        http.close();
        jdbc.update("DELETE FROM users WHERE email = ?", email);
        jdbc.update("DELETE FROM balls WHERE match_id = ?", fixture);
        jdbc.update("DELETE FROM matches WHERE id = ?", fixture);
    }

    @Test
    void signupNormalizesEmailIgnoresRoleAndReturnsOnlyPublicFields() throws Exception {
        var body = Map.of("email", "  " + email.toUpperCase(Locale.ROOT) + "  ", "password", password,
                "name", "A fan", "role", "admin", "authorities", "ROLE_ADMIN");
        var signup = post("/api/auth/signup", body, null, 201);
        String token = assertResult(signup, "fan");
        var hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE email = ?", String.class, email);
        assertThat(encoder.matches(password, hash)).isTrue();
        assertThat(hash.equals(password)).isFalse();
        post(simulate, null, token, 403);
        post("/api/auth/signup", Map.of("email", email, "name", "Duplicate", "password", password), null, 409);
        // Exercise the database constraint directly, independent of signup validation.
        assertThat(jdbc.update("""
                INSERT INTO users (email, name, password_hash)
                SELECT upper(email) || ' ', name, password_hash FROM users WHERE email = ?
                ON CONFLICT DO NOTHING
                """, email)).isZero();
        assertThatThrownBy(() -> auth.bootstrapAdmin(email, password)).isInstanceOf(IllegalStateException.class);
        var login = post("/api/auth/login", Map.of("email", email, "password", password), null, 200);
        assertThat(token.equals(assertResult(login, "fan"))).isFalse();
        post("/api/auth/login", Map.of("email", email, "password", password + "x"), null, 401);
        post("/api/auth/login", Map.of("email", "unknown-" + email, "password", password), null, 401);
        post("/api/auth/signup", Map.of("email", email, "name", " ", "password", password), null, 400);
    }

    @Test
    void adminOnlyAndExpiredTokensFailClosed() throws Exception {
        createMatch();
        post(simulate, null, null, 401);
        post(simulate, null, UUID.randomUUID().toString(), 401);
        String token = adminLogin();
        var ball = post(simulate, null, token, 200);
        assertThat(ball.get("seq").asLong()).isOne();
        assertThat(ball.get("match_id").asString()).isEqualTo(fixture);
        assertThat(jdbc.update("""
                UPDATE access_tokens SET expires_at = CURRENT_TIMESTAMP - INTERVAL '1 second'
                WHERE user_id = (SELECT id FROM users WHERE email = ?)
                """, email)).isOne();
        post(simulate, null, token, 401);
        assertThat(matches.scoreboard(fixture).seq()).isOne();
    }

    @Test
    void adminAndSchedulerWriterContendForSameLock(@Autowired DataSource db) throws Exception {
        createMatch();
        String token = adminLogin();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            // Hold this fixture's row until both the scheduler's writer and the HTTP call are waiting.
            var gate = db.getConnection();
            try (gate; var lock = gate.prepareStatement("SELECT id FROM matches WHERE id = ? FOR UPDATE")) {
                gate.setAutoCommit(false);
                lock.setString(1, fixture);
                lock.executeQuery().close();
                var tick = pool.submit(() -> matches.simulate(fixture));
                var admin = pool.submit(() -> post(simulate, null, token, 200));
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        SELECT count(*) FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock'
                          AND query LIKE 'SELECT id FROM matches WHERE id = % FOR UPDATE%'
                        """, Integer.class) >= 2);
                gate.commit();
                assertThat(new long[] {tick.get(10, TimeUnit.SECONDS).seq(),
                        admin.get(10, TimeUnit.SECONDS).get("seq").asLong()}).containsExactlyInAnyOrder(1L, 2L);
            }
        }
        assertThat(jdbc.queryForList("SELECT seq FROM balls WHERE match_id = ? ORDER BY seq", Long.class, fixture))
                .containsExactly(1L, 2L);
    }

    private void createMatch() {
        jdbc.update("INSERT INTO matches (id, team_a, team_b) VALUES (?, 'A', 'B')", fixture);
    }

    private String adminLogin() throws Exception {
        auth.bootstrapAdmin(email, password);
        var result = post("/api/auth/login", Map.of("email", email, "password", password), null, 200);
        return assertResult(result, "admin");
    }

    private String assertResult(JsonNode result, String role) {
        assertThat(result.propertyNames()).containsExactlyInAnyOrder("token", "user");
        assertThat(result.get("token").asString().isBlank()).isFalse();
        var user = result.get("user");
        assertThat(user.propertyNames()).containsExactlyInAnyOrder("id", "name", "email", "role");
        assertThat(user.get("role").asString()).isEqualTo(role);
        assertThat(user.get("email").asString()).isEqualTo(email);
        return result.get("token").asString();
    }

    private JsonNode post(String path, Object body, String token, int expected) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        var request = builder.POST(body == null ? HttpRequest.BodyPublishers.noBody() :
                HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("POST " + path).isEqualTo(expected);
        return expected < 300 ? json.readTree(response.body()) : null;
    }
}
