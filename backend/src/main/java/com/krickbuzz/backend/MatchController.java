package com.krickbuzz.backend;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/matches")
public class MatchController {

    private final JdbcTemplate jdbc;
    private final MatchService matches;

    public MatchController(JdbcTemplate jdbc, MatchService matches) {
        this.jdbc = jdbc;
        this.matches = matches;
    }

    @GetMapping
    public List<Map<String, Object>> getMatches() {
        return jdbc.queryForList("""
            SELECT id, team_a, team_b
            FROM matches
            ORDER BY id
            """);
    }

    @GetMapping("/{matchId}/scoreboard")
    public Scoreboard getScoreboard(@PathVariable("matchId") String matchId) {
        return matches.scoreboard(matchId);
    }

    @PostMapping("/{matchId}/simulate")
    public Map<String, Object> simulate(@PathVariable("matchId") String matchId) {
        return matches.simulate(matchId).row();
    }

    @GetMapping("/{matchId}/balls")
    public Map<String, Object> getBalls(
            @PathVariable("matchId") String matchId,
            @RequestParam(name = "since", defaultValue = "0") long since) {

        List<Map<String, Object>> balls = jdbc.queryForList("""
            SELECT match_id, seq, demo_cycle,
                   innings, over_no, ball_no,
                   bat_runs, wide_runs, no_ball_runs,
                   bye_runs, leg_bye_runs, is_legal,
                   batter_id, non_striker_id, is_wicket
            FROM balls
            WHERE match_id = ?
              AND seq > ?
            ORDER BY seq ASC
            """, matchId, since);

        return Map.of("balls", balls);
    }
}
