package com.krickbuzz.backend;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class ChatStore {
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    ChatStore(JdbcTemplate jdbc, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.events = events;
    }

    // Autocommit this before validation and moderation. PostgreSQL serializes conflicting
    // upserts on just this fan/match pair. Only the oldest of the last five times matters.
    void reserveAttempt(String matchId, UUID fan) {
        int admitted = jdbc.update("""
                INSERT INTO chat_rate_limits AS r (match_id, user_id, attempts)
                SELECT id, ?, ARRAY[clock_timestamp()] FROM matches WHERE id = ?
                ON CONFLICT (match_id, user_id) DO UPDATE
                SET attempts = array_append(
                    CASE WHEN cardinality(r.attempts) = 5 THEN r.attempts[2:5] ELSE r.attempts END,
                    clock_timestamp())
                WHERE cardinality(r.attempts) < 5
                   OR r.attempts[1] <= clock_timestamp() - INTERVAL '10 seconds'
                """, fan, matchId);
        if (admitted == 0) {
            requireMatch(matchId);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "At most 5 chat requests per match in 10 seconds");
        }
    }

    @Transactional
    public ChatMessage save(String matchId, UUID fan, String text) {
        var message = jdbc.queryForObject("""
                WITH saved AS (
                    INSERT INTO chat_messages (match_id, user_id, text) VALUES (?, ?, ?)
                    RETURNING *
                )
                SELECT s.*, u.name FROM saved s JOIN users u ON u.id = s.user_id
                """, ChatStore::read, matchId, fan, text);
        events.publishEvent(message);
        return message;
    }

    List<ChatMessage> recent(String matchId, int limit) {
        requireMatch(matchId);
        return jdbc.query("""
                SELECT m.*, u.name FROM (
                    SELECT * FROM chat_messages WHERE match_id = ? ORDER BY id DESC LIMIT ?
                ) m JOIN users u ON u.id = m.user_id ORDER BY m.id
                """, ChatStore::read, matchId, limit);
    }

    private void requireMatch(String matchId) {
        if (!jdbc.queryForObject("SELECT EXISTS (SELECT FROM matches WHERE id = ?)", Boolean.class, matchId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        }
    }

    private static ChatMessage read(ResultSet rs, int row) throws SQLException {
        String name = rs.getString("name");
        return new ChatMessage(rs.getLong("id"), rs.getString("match_id"), rs.getObject("user_id", UUID.class),
                name.contains("@") ? "Fan" : name, rs.getString("text"), rs.getTimestamp("created_at").toInstant());
    }
}
