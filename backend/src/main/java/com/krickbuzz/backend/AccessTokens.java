package com.krickbuzz.backend;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.keygen.Base64StringKeyGenerator;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.stereotype.Component;

@Component
class AccessTokens implements OpaqueTokenIntrospector {
    private final Base64StringKeyGenerator keys =
            new Base64StringKeyGenerator(Base64.getUrlEncoder().withoutPadding(), 32);
    private final JdbcTemplate jdbc;

    AccessTokens(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    String issue(UUID userId) {
        String token = keys.generateKey();
        jdbc.update("DELETE FROM access_tokens WHERE user_id = ? AND expires_at <= CURRENT_TIMESTAMP", userId);
        jdbc.update("INSERT INTO access_tokens (user_id, token_hash) VALUES (?, ?)", userId, digest(token));
        return token;
    }

    @Override
    public OAuth2AuthenticatedPrincipal introspect(String token) {
        // Resolve the current role from PostgreSQL on every authenticated request.
        return jdbc.query("""
                SELECT u.id, u.role FROM access_tokens t JOIN users u ON u.id = t.user_id
                WHERE t.token_hash = ? AND t.expires_at > CURRENT_TIMESTAMP
                """, (rs, i) -> {
            String id = rs.getString("id");
            String role = rs.getString("role").toUpperCase(Locale.ROOT);
            return new DefaultOAuth2AuthenticatedPrincipal(id, Map.of("sub", id),
                    List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        }, digest(token)).stream().findFirst()
                .orElseThrow(() -> new BadOpaqueTokenException("Invalid or expired token"));
    }

    // Tokens have 256 random bits. Only a fixed-length lookup digest goes into PostgreSQL.
    private static byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
