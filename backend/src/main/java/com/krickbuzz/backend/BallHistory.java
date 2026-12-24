package com.krickbuzz.backend;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class BallHistory {
    private final JdbcTemplate jdbc;

    BallHistory(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    long upperBound(String matchId) {
        return jdbc.queryForObject("SELECT COALESCE(MAX(seq), 0) FROM balls WHERE match_id = ?",
                Long.class, matchId);
    }

    // Return the connection to the pool before the first potentially slow socket write.
    List<BallEvent> page(String matchId, long since, long through) {
        return jdbc.queryForList("""
                SELECT %s FROM balls
                WHERE match_id = ? AND seq > ? AND seq <= ?
                ORDER BY seq ASC LIMIT 64
                """.formatted(BallEvent.COLUMNS), matchId, since, through)
                .stream().map(DeliveryCommentary::enrich).map(BallEvent::new).toList();
    }
}
