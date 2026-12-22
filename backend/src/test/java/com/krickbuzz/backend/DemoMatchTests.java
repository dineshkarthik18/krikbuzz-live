package com.krickbuzz.backend;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Transactional
class DemoMatchTests {

    private static final Delivery DOT = new Delivery(0, 0, 0, false);
    private static final Delivery SINGLE = new Delivery(1, 0, 0, false);
    private static final Delivery WIDE = new Delivery(0, 1, 0, false);
    private static final Delivery WICKET = new Delivery(0, 0, 0, true);

    @Autowired JdbcTemplate jdbc;
    @Autowired MatchService matches;

    private final String id = "fixture-" + UUID.randomUUID();

    @BeforeEach
    void createIsolatedMatch() {
        jdbc.update("INSERT INTO matches (id, team_a, team_b) VALUES (?, 'A', 'B')", id);
    }

    @Test
    void schedulerIsOffByDefault(@Autowired ApplicationContext context) {
        assertThat(context.getBeansOfType(DemoScheduler.class)).isEmpty();
    }

    @Test
    void wideAndNoBallWithFourRunsLeaveTheFirstBallPending() {
        matches.append(id, WIDE);
        matches.append(id, new Delivery(4, 0, 1, false));
        var score = matches.scoreboard(id);
        assertThat(score.runs()).isEqualTo(6);
        assertThat(score.legalBalls()).isZero();
        assertThat(score.overs()).isEqualTo("0.0");
        assertThat(score.runRate()).isZero();

        matches.append(id, DOT);
        assertLastBall(0, 1, 1, 2);
        assertThat(matches.scoreboard(id).seq()).isEqualTo(3);
    }

    @Test
    void wicketOnSixthLegalBallReplacesStrikerThenSwapsEnds() {
        for (int i = 0; i < 5; i++) {
            matches.append(id, DOT);
        }
        matches.append(id, WIDE);
        matches.append(id, WICKET);
        assertLastBall(0, 6, 1, 2);
        var score = matches.scoreboard(id);
        assertThat(score.wickets()).isOne();
        assertThat(score.overs()).isEqualTo("1.0");

        matches.append(id, DOT);
        assertLastBall(1, 1, 2, 3);
    }

    @Test
    void runRateUsesFractionalOversRatherThanDisplayNotation() {
        for (int i = 0; i < 26; i++) {
            matches.append(id, SINGLE);
        }
        matches.append(id, WIDE);
        var score = matches.scoreboard(id);
        assertThat(score.overs()).isEqualTo("4.2");
        assertThat(score.legalBalls()).isEqualTo(26);
        assertThat(score.runs()).isEqualTo(27);
        assertThat(score.runRate()).isEqualByComparingTo("6.23");
    }

    @Test
    void allOutThenWinningWideRollsToNextCycleWithoutResettingSequence() {
        matches.append(id, SINGLE);
        for (int i = 0; i < 10; i++) {
            matches.append(id, WICKET);
        }
        assertThat(matches.scoreboard(id).wickets()).isEqualTo(10);

        matches.append(id, WIDE); // Level scores.
        matches.append(id, WIDE); // Chase won.
        var chase = matches.scoreboard(id);
        assertThat(chase.innings()).isEqualTo(2);
        assertThat(chase.runs()).isEqualTo(2);
        assertThat(chase.legalBalls()).isZero();
        assertThat(chase.wickets()).isZero();

        matches.append(id, DOT);
        var next = matches.scoreboard(id);
        assertThat(next.seq()).isEqualTo(14);
        assertThat(next.demoCycle()).isEqualTo(2);
        assertThat(next.innings()).isOne();
        assertThat(next.runs()).isZero();
        assertThat(next.legalBalls()).isOne();
        assertLastBall(0, 1, 1, 2);
    }

    @Test
    void freshWriterResumesAtLastBallOfTwentiethOverFromPersistedState() {
        // Preload 119 dots, exchanging ends once per completed over.
        jdbc.update("""
            INSERT INTO balls (match_id, seq, demo_cycle, innings, over_no, ball_no,
                               batter_id, non_striker_id)
            SELECT ?, n, 1, 1, (n-1)/6, (n-1)%6+1,
                   1 + ((n-1)/6)%2, 2 - ((n-1)/6)%2
            FROM generate_series(1, 119) AS deliveries(n)
            """, id);
        var restarted = new MatchService(jdbc, event -> {}, new Predictions(jdbc));
        restarted.append(id, WIDE);
        restarted.append(id, SINGLE);
        assertLastBall(19, 6, 2, 1);
        assertThat(restarted.scoreboard(id).overs()).isEqualTo("20.0");

        restarted.append(id, DOT);
        var second = restarted.scoreboard(id);
        assertThat(second.seq()).isEqualTo(122);
        assertThat(second.innings()).isEqualTo(2);
        assertThat(second.runs()).isZero();
        assertLastBall(0, 1, 1, 2);
    }

    private void assertLastBall(int over, int ball, int striker, int partner) {
        var actual = jdbc.queryForObject("""
            SELECT over_no, ball_no, batter_id, non_striker_id
            FROM balls WHERE match_id = ? ORDER BY seq DESC LIMIT 1
            """, (rs, row) -> new int[] {rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)}, id);
        assertThat(actual).containsExactly(over, ball, striker, partner);
    }
}
