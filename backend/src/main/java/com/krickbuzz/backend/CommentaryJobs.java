package com.krickbuzz.backend;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.krickbuzz.backend.GenerationProvider.Fact;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class CommentaryJobs {
    record Batch(String matchId, UUID lease, List<Fact> facts) {}
    record Published(@JsonProperty("match_id") String matchId, long seq, String line) {
        @JsonProperty("type")
        public String type() { return "commentary"; }
    }
    private record Candidate(Fact fact, boolean due) {}

    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    CommentaryJobs(JdbcTemplate jdbc, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.events = events;
    }

    Optional<String> nextMatch() {
        return jdbc.queryForList("""
                SELECT match_id FROM (
                    (SELECT match_id, commentary_queued_at AS queued_at FROM balls
                     WHERE commentary_queued_at IS NOT NULL ORDER BY commentary_queued_at LIMIT 1)
                    UNION ALL
                    (SELECT match_id, queued_at FROM ball_commentary
                     WHERE status IN ('pending','processing') AND available_at <= clock_timestamp()
                     ORDER BY queued_at LIMIT 1)
                ) q ORDER BY queued_at LIMIT 1
                """, String.class).stream().findFirst();
    }

    @Transactional
    public Optional<Batch> claim(String matchId) {
        // Transfer only committed markers. A crash rolls back both the marker
        // clear and the job insert. Cricket fields are never updated.
        jdbc.update("""
                WITH selected AS (
                    SELECT match_id, seq, commentary_queued_at FROM balls
                    WHERE match_id = ? AND commentary_queued_at IS NOT NULL
                    ORDER BY seq LIMIT 32 FOR UPDATE SKIP LOCKED
                ), moved AS (
                    UPDATE balls b SET commentary_queued_at = NULL FROM selected s
                    WHERE b.match_id = s.match_id AND b.seq = s.seq
                    RETURNING b.match_id, b.seq, s.commentary_queued_at
                )
                INSERT INTO ball_commentary (match_id, seq, queued_at)
                SELECT * FROM moved ON CONFLICT (match_id, seq) DO NOTHING
                """, matchId);
        jdbc.update("""
                UPDATE ball_commentary SET status = 'failed', lease_id = NULL, last_error = 'lease_expired'
                WHERE match_id = ? AND status = 'processing' AND attempts >= 3
                  AND available_at <= clock_timestamp()
                """, matchId);
        var candidates = jdbc.query("""
                SELECT b.*, (c.attempts > 0 OR c.queued_at <= clock_timestamp() - INTERVAL '8 seconds') AS due
                FROM ball_commentary c JOIN balls b USING (match_id, seq)
                WHERE c.match_id = ? AND c.status IN ('pending','processing')
                  AND c.available_at <= clock_timestamp() AND c.attempts < 3
                ORDER BY c.seq LIMIT 4 FOR UPDATE OF c SKIP LOCKED
                """, (rs, n) -> new Candidate(fact(rs), rs.getBoolean("due")), matchId);
        if (candidates.size() < 4 && candidates.stream().noneMatch(Candidate::due)) return Optional.empty();

        UUID lease = UUID.randomUUID();
        for (var item : candidates) {
            jdbc.update("""
                    UPDATE ball_commentary SET status = 'processing', lease_id = ?, attempts = attempts + 1,
                        available_at = clock_timestamp() + INTERVAL '30 seconds'
                    WHERE match_id = ? AND seq = ?
                    """, lease, matchId, item.fact().seq());
        }
        return Optional.of(new Batch(matchId, lease, candidates.stream().map(Candidate::fact).toList()));
    }

    @Transactional
    public void complete(Batch batch, Map<Long, String> lines) {
        for (var item : batch.facts()) {
            String line = lines.get(item.seq());
            int saved = jdbc.update("""
                    UPDATE ball_commentary SET status = 'ready', line = ?, lease_id = NULL, last_error = NULL
                    WHERE match_id = ? AND seq = ? AND lease_id = ? AND status = 'processing'
                    """, line, batch.matchId(), item.seq(), batch.lease());
            if (saved == 1) events.publishEvent(new Published(batch.matchId(), item.seq(), line));
        }
    }

    void failed(Batch batch, String code) {
        if ("budget_exhausted".equals(code) || "disabled".equals(code)) {
            jdbc.update("""
                    UPDATE ball_commentary SET status = 'pending', lease_id = NULL, last_error = ?,
                        attempts = attempts - 1, available_at = clock_timestamp() + INTERVAL '1 minute'
                    WHERE match_id = ? AND lease_id = ?
                    """, code, batch.matchId(), batch.lease());
            return;
        }
        jdbc.update("""
                UPDATE ball_commentary SET status = CASE WHEN attempts >= 3 THEN 'failed' ELSE 'pending' END,
                    lease_id = NULL, last_error = ?,
                    available_at = clock_timestamp() + INTERVAL '5 seconds' * attempts
                WHERE match_id = ? AND lease_id = ?
                """, code, batch.matchId(), batch.lease());
    }

    List<Map<String, Object>> read(String matchId, long since) {
        return jdbc.queryForList("""
                SELECT seq, status, attempts, last_error, line FROM ball_commentary
                WHERE match_id = ? AND seq > ?
                UNION ALL
                SELECT seq, 'pending', 0, NULL, NULL FROM balls
                WHERE match_id = ? AND seq > ? AND commentary_queued_at IS NOT NULL
                ORDER BY seq LIMIT 100
                """, matchId, since, matchId, since);
    }

    private static Fact fact(ResultSet rs) throws SQLException {
        int batter = rs.getInt("batter_id");
        int runs = rs.getInt("bat_runs");
        var parts = new ArrayList<String>();
        if (runs > 0) parts.add("Batter " + batter + " scores " + runs + (runs == 1 ? " run." : " runs."));
        addExtra(parts, rs.getInt("wide_runs"), "wide");
        addExtra(parts, rs.getInt("no_ball_runs"), "no-ball extra");
        addExtra(parts, rs.getInt("bye_runs"), "bye");
        addExtra(parts, rs.getInt("leg_bye_runs"), "leg-bye");
        if (rs.getBoolean("is_wicket")) parts.add("A wicket falls.");
        if (parts.isEmpty()) parts.add("Dot ball for batter " + batter + ".");
        return new Fact(rs.getLong("seq"), String.join(" ", parts));
    }

    private static void addExtra(List<String> parts, int count, String kind) {
        if (count > 0) parts.add(count + " " + kind + (count == 1 ? "." : "s."));
    }
}
