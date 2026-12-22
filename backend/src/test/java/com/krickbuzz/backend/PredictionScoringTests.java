package com.krickbuzz.backend;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Transactional
class PredictionScoringTests {
    @Autowired MatchService matches;
    @Autowired Predictions predictions;
    @Autowired AuthService auth;
    @Autowired JdbcTemplate jdbc;

    private final String match = "prediction-" + UUID.randomUUID();
    private static final Delivery DOT = new Delivery(0, 0, 0, false);
    private static final Delivery WIDE = new Delivery(0, 1, 0, false);
    private static final Delivery WICKET = new Delivery(0, 0, 0, true);

    @BeforeEach
    void fixture() {
        jdbc.update("INSERT INTO matches VALUES (?, 'A', 'B')", match);
    }

    private UUID fan(String name) {
        return auth.signup(UUID.randomUUID() + "@example.invalid", UUID.randomUUID().toString(), name).user().id();
    }

    @ParameterizedTest
    @CsvSource({"5,10,3,0", "6,3,10,3", "10,3,10,3", "11,0,3,10"})
    void boundariesIncludeAllExtrasAndSettleOnlyOnce(int total, long low, long middle, long high) {
        UUID a = fan("Low"), b = fan("Middle"), c = fan("High");
        matches.predict(match, a, 1, 0, "0-5");
        matches.predict(match, b, 1, 0, "6-10");
        matches.predict(match, c, 1, 0, "11+");

        matches.append(match, WIDE);
        matches.append(match, new Delivery(0, 0, 1, false));
        // The simulator does not generate byes or leg-byes. Include one of each in this fixture.
        jdbc.update("""
                INSERT INTO balls (match_id, seq, demo_cycle, innings, over_no, ball_no,
                                   batter_id, non_striker_id, bye_runs, leg_bye_runs)
                VALUES (?, 3, 1, 1, 0, 1, 1, 2, 1, 0), (?, 4, 1, 1, 0, 2, 2, 1, 0, 1)
                """, match, match);
        matches.append(match, new Delivery(1, 0, 0, false));
        matches.append(match, DOT);
        matches.append(match, DOT);
        assertThat(predictions.leaderboard(match)).isEmpty();
        matches.append(match, new Delivery(total - 5, 0, 0, false));

        var board = predictions.leaderboard(match);
        assertThat(board).containsExactlyInAnyOrder(new Predictions.Entry(a, "Low", low),
                new Predictions.Entry(b, "Middle", middle), new Predictions.Entry(c, "High", high));
        assertThat(board).extracting(Predictions.Entry::score).containsExactly(10L, 3L, Math.min(low, high));
        assertThat(predictions.settle(match, new Predictions.Target(1, 1, 0), false)).isFalse();
        assertThat(predictions.leaderboard(match)).isEqualTo(board);
        assertThat(jdbc.queryForList("SELECT over_runs FROM predictions WHERE match_id = ?", Integer.class, match))
                .containsExactly(total, total, total);
    }

    @Test
    void earlyEndScoresPartialOverVoidsUnplayedOverAndReopensSameKeyNextCycle() {
        UUID fan = fan("Fan");
        matches.predict(match, fan, 1, 0, "0-5");
        matches.append(match, WICKET);
        matches.predict(match, fan, 1, 1, "0-5");
        for (int i = 2; i <= 7; i++) matches.append(match, WICKET);
        matches.predict(match, fan, 1, 2, "0-5");
        for (int i = 8; i <= 10; i++) matches.append(match, WICKET);
        assertThat(predictions.leaderboard(match).getFirst().score()).isEqualTo(20);

        matches.predict(match, fan, 2, 0, "6-10");
        matches.append(match, WIDE); // Chase ends with zero legal deliveries.
        assertThat(jdbc.queryForList("""
                SELECT status FROM predictions WHERE match_id = ? ORDER BY innings, over_no
                """, String.class, match)).containsExactly("scored", "scored", "void", "scored");
        assertThat(predictions.leaderboard(match).getFirst().score()).isEqualTo(23);
        assertThat(matches.predict(match, fan, 1, 0, "11+").cycle()).isEqualTo(2);
        for (int i = 0; i < 6; i++) matches.append(match, new Delivery(2, 0, 0, false));
        assertThat(predictions.leaderboard(match).getFirst().score()).isEqualTo(33);
    }

    @Test
    void betweenOversTheUpcomingOverStaysOpenUntilItsFirstDelivery() {
        UUID first = fan("First"), second = fan("Second");
        jdbc.update("""
                INSERT INTO balls (match_id, seq, demo_cycle, innings, over_no, ball_no,
                                   batter_id, non_striker_id)
                SELECT ?, n, 1, 1, (n-1)/6, (n-1)%6+1, 1, 2 FROM generate_series(1,113) n
                """, match);
        matches.predict(match, first, 1, 19, "0-5");
        matches.append(match, DOT); // Completes over 18.
        matches.predict(match, second, 1, 19, "6-10");
        matches.append(match, WIDE);
        matches.predict(match, first, 2, 0, "0-5");
        assertThat(predictions.leaderboard(match)).isEmpty();
        for (int i = 0; i < 6; i++) matches.append(match, DOT);
        assertThat(predictions.leaderboard(match)).extracting(Predictions.Entry::score)
                .containsExactly(10L, 3L);
        matches.predict(match, second, 2, 0, "11+");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM predictions WHERE match_id = ? AND innings = 2 AND status = 'pending'
                """, Integer.class, match)).isEqualTo(2);
    }

    @Test
    void tiesUseStableUserIdOrderAndHideEmailLikeNames() {
        UUID a = fan("private@example.invalid"), b = fan("Fan");
        for (var id : List.of(a, b)) matches.predict(match, id, 1, 0, "0-5");
        for (int i = 0; i < 6; i++) matches.append(match, DOT);
        var board = predictions.leaderboard(match);
        assertThat(board).extracting(Predictions.Entry::name).containsOnly("Fan");
        assertThat(board).extracting(entry -> entry.userId().toString()).isSorted();
        assertThat(predictions.leaderboard(match)).isEqualTo(board);
    }
}
