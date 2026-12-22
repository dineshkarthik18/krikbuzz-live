package com.krickbuzz.backend;

import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

@Repository
class Predictions {
    record Target(int cycle, int innings, int over) {}
    record Entry(@JsonProperty("user_id") UUID userId, String name, long score) {}

    private final JdbcTemplate jdbc;

    Predictions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // MatchService holds the same row lock for this insert and for delivery writes.
    void insert(String matchId, UUID fan, Target target, String bucket) {
        int inserted = jdbc.update("""
                INSERT INTO predictions (match_id, demo_cycle, innings, over_no, user_id, bucket)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (match_id, demo_cycle, innings, over_no, user_id) DO NOTHING
                """, matchId, target.cycle(), target.innings(), target.over(), fan, bucket);
        if (inserted == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Duplicate prediction for this over");
        }
    }

    boolean settle(String matchId, Target target, boolean inningsEnded) {
        int scored = jdbc.update("""
                UPDATE predictions p SET status = 'scored', over_runs = totals.runs
                FROM (
                    SELECT match_id, demo_cycle, innings, over_no,
                           SUM(bat_runs + wide_runs + no_ball_runs + bye_runs + leg_bye_runs) AS runs
                    FROM balls
                    WHERE match_id = ? AND demo_cycle = ? AND innings = ? AND over_no = ?
                    GROUP BY match_id, demo_cycle, innings, over_no
                ) totals
                WHERE (p.match_id, p.demo_cycle, p.innings, p.over_no) =
                      (totals.match_id, totals.demo_cycle, totals.innings, totals.over_no)
                  AND p.status = 'pending'
                """, matchId, target.cycle(), target.innings(), target.over());
        if (inningsEnded) {
            // An unplayed over is not an over that scored zero.
            jdbc.update("""
                    UPDATE predictions SET status = 'void'
                    WHERE match_id = ? AND demo_cycle = ? AND innings = ?
                      AND over_no > ? AND status = 'pending'
                    """, matchId, target.cycle(), target.innings(), target.over());
        }
        return scored > 0;
    }

    List<Entry> leaderboard(String matchId) {
        return jdbc.query("""
                SELECT p.user_id, CASE WHEN strpos(u.name, '@') > 0 THEN 'Fan' ELSE u.name END AS display_name,
                       SUM(p.points) AS score
                FROM predictions p JOIN users u ON u.id = p.user_id
                WHERE p.match_id = ? AND p.status = 'scored'
                GROUP BY p.user_id, u.name
                ORDER BY score DESC, p.user_id ASC
                """, (rs, row) -> new Entry(rs.getObject("user_id", UUID.class),
                rs.getString("display_name"), rs.getLong("score")), matchId);
    }
}
