package com.krickbuzz.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.application.name=limit-tests")
class RequestLimitsTests {
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired JdbcTemplate jdbc;
    private int serial;

    @Test
    void slidingExpiryAndCapacityDoNotEvictActiveQuotas() {
        var clock = new AtomicLong();
        var window = new RequestLimits.Window(2, 2, clock::get);
        assertThat(window.retryAfter("a")).isZero();
        assertThat(window.retryAfter("b")).isZero();
        clock.set(TimeUnit.SECONDS.toNanos(10));
        assertThat(window.retryAfter("a")).isZero();
        assertThat(window.retryAfter("c")).isEqualTo(50);
        assertThat(window.retryAfter("a")).isEqualTo(50);
        clock.set(TimeUnit.MINUTES.toNanos(1) - 1);
        assertThat(window.retryAfter("a")).isOne();
        clock.incrementAndGet();
        assertThat(window.retryAfter("c")).isZero();
        assertThat(window.retryAfter("a")).isZero();
        assertThat(window.retryAfter("a")).isEqualTo(10);
    }

    @Test
    void concurrentAdmissionsAreAtomic() {
        var window = new RequestLimits.Window(5, 10, () -> 0);
        var accepted = new AtomicInteger();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 100; i++) pool.execute(() -> {
                if (window.retryAfter("peer") == 0) accepted.incrementAndGet();
            });
        }
        assertThat(accepted.get()).isEqualTo(5);
    }

    @Test
    void changingForwardedHeadersCannotResetIndependentPeerOrIdentityLimits() throws Exception {
        String email = UUID.randomUUID() + "@example.invalid";
        String password = UUID.randomUUID().toString();
        String login = "/api/auth/login";
        String ask = "/api/matches/demo/ask";
        try (var client = HttpClient.newHttpClient()) {
            var fan = auth.signup(email, password, "Test fan");
            for (int i = 1; i <= 6; i++) {
                post(client, "/api/auth/signup", Map.of(), null, i <= 5 ? 400 : 429);
            }
            post(client, login, Map.of("email", email, "password", password), null, 200);
            for (int i = 2; i <= 9; i++) {
                String address = i % 2 == 0 ? email : " " + email.toUpperCase(Locale.ROOT) + " ";
                post(client, login, Map.of("email", address, "password", password + "x"), null,
                        i <= 8 ? 401 : 429);
            }
            for (int i = 10; i <= 16; i++) post(client, login, Map.of(), null, i <= 15 ? 400 : 429);
            for (int i = 1; i <= 13; i++) {
                post(client, i == 13 ? "/api/matches/other/ask" : ask, Map.of(), fan.token(), i <= 12 ? 400 : 429);
            }
            for (int i = 14; i <= 31; i++) post(client, ask, Map.of(), null, i <= 30 ? 401 : 429);
        } finally {
            jdbc.update("DELETE FROM users WHERE email = ?", email);
        }
    }

    private void post(HttpClient client, String path, Map<String, String> body, String token, int status)
            throws Exception {
        String address = "192.0.2." + (++serial);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Forwarded", "for=" + address)
                .header("X-Forwarded-For", address)
                .header("X-Real-IP", address)
                .header("CF-Connecting-IP", address)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (token != null) request.header("Authorization", "Bearer " + token);
        var result = client.send(request.build(), HttpResponse.BodyHandlers.discarding());
        assertThat(result.statusCode()).as("%s request %d", path, serial).isEqualTo(status);
        if (status == 429) assertThat(result.headers().firstValueAsLong("Retry-After").orElseThrow())
                .isBetween(1L, 60L);
    }
}
