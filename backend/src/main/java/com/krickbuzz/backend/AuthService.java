package com.krickbuzz.backend;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class AuthService {
    record User(UUID id, String email, String name, String role) {}
    record Result(String token, User user) {
        @Override public String toString() { return "Result[redacted]"; }
    }

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final AccessTokens tokens;
    private final String dummyHash;

    AuthService(JdbcTemplate jdbc, PasswordEncoder passwords, AccessTokens tokens) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.tokens = tokens;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public Result signup(String email, String password, String name) {
        var user = create(email, password, name, "fan")
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Email already registered"));
        return new Result(tokens.issue(user.id()), user);
    }

    @Transactional
    public Result login(String email, String password) {
        var account = jdbc.query("""
                SELECT id, email, name, role, password_hash FROM users
                WHERE lower(btrim(email)) = lower(btrim(?))
                """, (rs, row) -> new Account(readUser(rs), rs.getString("password_hash")), email)
                .stream().findFirst();
        // Do the same expensive password check for an unknown email.
        boolean valid = passwords.matches(password, account.map(Account::hash).orElse(dummyHash));
        if (!valid || account.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }
        var user = account.get().user();
        return new Result(tokens.issue(user.id()), user);
    }

    @Transactional
    public void bootstrapAdmin(String email, String password) {
        if (create(email, password, "Local administrator", "admin").isPresent()) return;
        String role = jdbc.queryForObject(
                "SELECT role FROM users WHERE lower(btrim(email)) = lower(btrim(?))", String.class, email);
        if (!"admin".equals(role)) {
            throw new IllegalStateException("Admin bootstrap refused to promote an existing fan");
        }
    }

    private Optional<User> create(String email, String password, String name, String role) {
        return jdbc.query("""
                INSERT INTO users (email, password_hash, name, role)
                VALUES (lower(btrim(?)), ?, ?, ?)
                ON CONFLICT (lower(btrim(email))) DO NOTHING
                RETURNING id, email, name, role
                """, (rs, row) -> readUser(rs), email, passwords.encode(password), name, role)
                .stream().findFirst();
    }

    private record Account(User user, String hash) {}

    private static User readUser(ResultSet rs) throws SQLException {
        return new User(rs.getObject("id", UUID.class), rs.getString("email"),
                rs.getString("name"), rs.getString("role"));
    }
}
