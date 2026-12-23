package com.krickbuzz.backend;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;

@Component
final class RequestLimits {
    private final Window signup = new Window(5);
    private final Window login = new Window(15);
    private final Window ask = new Window(30);
    private final Window accounts = new Window(8);
    private final Window fans = new Window(12);

    // Construct inside the security chain only, before bearer lookup and MVC body parsing.
    OncePerRequestFilter peerFilter() {
        var paths = PathPatternRequestMatcher.withDefaults();
        var signupPath = paths.matcher(HttpMethod.POST, "/api/auth/signup");
        var loginPath = paths.matcher(HttpMethod.POST, "/api/auth/login");
        var askPath = paths.matcher(HttpMethod.POST, "/api/matches/*/ask");
        return new OncePerRequestFilter() {
            @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                    FilterChain chain) throws ServletException, IOException {
                Window quota = signupPath.matches(request) ? signup : loginPath.matches(request) ? login
                        : askPath.matches(request) ? ask : null;
                if (quota != null && limited(quota, request.getRemoteAddr(), response)) {
                    response.setStatus(429);
                    return;
                }
                chain.doFilter(request, response);
            }
        };
    }

    void checkLogin(String email, HttpServletResponse response) {
        check(accounts, email.strip().toLowerCase(Locale.ROOT), response);
    }

    void checkAsk(String fanId, HttpServletResponse response) {
        check(fans, fanId, response);
    }

    private static void check(Window quota, String key, HttpServletResponse response) {
        if (limited(quota, key, response)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Try again later");
        }
    }

    private static boolean limited(Window quota, String key, HttpServletResponse response) {
        long seconds = quota.retryAfter(key);
        if (seconds == 0) return false;
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
        return true;
    }

    static final class Window {
        private static final long MINUTE = TimeUnit.MINUTES.toNanos(1);
        private final int limit;
        private final int capacity;
        private final LongSupplier clock;
        // Ordered by last admission. Rejections never refresh or evict active keys.
        private final LinkedHashMap<String, ArrayDeque<Long>> admissions = new LinkedHashMap<>();

        Window(int limit) {
            this(limit, 4096, System::nanoTime);
        }

        Window(int limit, int capacity, LongSupplier clock) {
            this.limit = limit;
            this.capacity = capacity;
            this.clock = clock;
        }

        synchronized long retryAfter(String key) {
            long now = clock.getAsLong();
            while (!admissions.isEmpty() && now - admissions.firstEntry().getValue().getLast() >= MINUTE) {
                admissions.pollFirstEntry();
            }
            var times = admissions.get(key);
            if (times == null) {
                if (admissions.size() >= capacity) {
                    return remaining(now, admissions.firstEntry().getValue().getLast());
                }
                times = new ArrayDeque<>();
            }
            while (!times.isEmpty() && now - times.getFirst() >= MINUTE) times.removeFirst();
            if (times.size() >= limit) return remaining(now, times.getFirst());
            times.addLast(now);
            admissions.putLast(key, times);
            return 0;
        }

        private static long remaining(long now, long timestamp) {
            return 1 + TimeUnit.NANOSECONDS.toSeconds(MINUTE - (now - timestamp) - 1);
        }
    }
}
