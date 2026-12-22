package com.krickbuzz.backend;

import java.util.Map;

record BallEvent(Map<String, Object> row, boolean leaderboardChanged) {
    BallEvent(Map<String, Object> row) {
        this(row, false);
    }

    // Live and replay messages use the same persisted fields, including generated is_legal.
    static final String COLUMNS = """
            match_id, seq, demo_cycle, innings, over_no, ball_no, bat_runs,
            wide_runs, no_ball_runs, bye_runs, leg_bye_runs, is_legal,
            batter_id, non_striker_id, is_wicket
            """;

    String matchId() {
        return (String) row.get("match_id");
    }

    long seq() {
        return ((Number) row.get("seq")).longValue();
    }
}
