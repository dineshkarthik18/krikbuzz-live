package com.krickbuzz.backend;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class MatchService {

    private static final int INNINGS_BALLS = 20 * 6;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;
    private final Predictions predictions;
    private boolean queueCommentary;

    MatchService(JdbcTemplate jdbc, ApplicationEventPublisher events, Predictions predictions) {
        this.jdbc = jdbc;
        this.events = events;
        this.predictions = predictions;
    }

    @Autowired
    void configureCommentary(AiSettings settings) {
        queueCommentary = settings.enabled();
    }

    Scoreboard scoreboard(String matchId) {
        return current(matchId).map(State::score)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No deliveries"));
    }

    @Transactional
    public BallEvent simulate(String matchId) {
        return append(matchId, Delivery.random());
    }

    private Optional<State> lockAndRead(String matchId) {
        // Separate statements: after waiting for the lock, read the winner's committed balls.
        if (jdbc.queryForList("SELECT id FROM matches WHERE id = ? FOR UPDATE", String.class, matchId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        }
        return current(matchId);
    }

    @Transactional
    public Predictions.Target predict(String matchId, UUID fan, int innings, int over, String bucket) {
        var target = lockAndRead(matchId).map(State::eligibleOver)
                .orElseGet(() -> new Predictions.Target(1, 1, 0));
        if (innings != target.innings() || over != target.over()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Over locked or not next. Eligible innings " + target.innings() + ", over " + target.over());
        }
        predictions.insert(matchId, fan, target, bucket);
        return target;
    }

    @Transactional
    public BallEvent append(String matchId, Delivery delivery) {
        Position next = lockAndRead(matchId).map(State::next)
                .orElseGet(() -> Position.open(1, 1, 1));

        var row = jdbc.queryForMap("""
                INSERT INTO balls (match_id, seq, demo_cycle, innings, over_no, ball_no,
                                   batter_id, non_striker_id, bat_runs, wide_runs, no_ball_runs, is_wicket,
                                   commentary_queued_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CASE WHEN ? THEN clock_timestamp() END)
                RETURNING %s
                """.formatted(BallEvent.COLUMNS), matchId, next.seq(), next.cycle(), next.innings(),
                next.legalBalls() / 6, next.legalBalls() % 6 + 1, next.batter(), next.partner(),
                delivery.batRuns(), delivery.wideRuns(), delivery.noBallRuns(), delivery.wicket(), queueCommentary);
        // Include this delivery in the persisted totals, including a chase won on an extra.
        State after = current(matchId).orElseThrow();
        boolean ended = after.inningsEnded();
        boolean fullOver = (boolean) row.get("is_legal") && after.score().legalBalls() % 6 == 0;
        boolean scored = (fullOver || ended) && predictions.settle(matchId,
                new Predictions.Target(next.cycle(), next.innings(), after.lastOver()), ended);
        var saved = new BallEvent(DeliveryCommentary.enrich(row), scored);
        events.publishEvent(saved);
        return saved;
    }

    // One statement gives HTTP readers a consistent position and score even during a tick.
    private Optional<State> current(String matchId) {
        return jdbc.query("""
                WITH latest AS (
                    SELECT * FROM balls WHERE match_id = ? ORDER BY seq DESC LIMIT 1
                ), totals AS (
                    SELECT b.innings,
                           SUM(b.bat_runs + b.wide_runs + b.no_ball_runs + b.bye_runs + b.leg_bye_runs) AS runs,
                           COUNT(*) FILTER (WHERE b.is_wicket) AS wickets,
                           COUNT(*) FILTER (WHERE b.is_legal) AS legal_balls
                    FROM balls b
                    JOIN latest l ON b.match_id = l.match_id AND b.demo_cycle = l.demo_cycle
                    GROUP BY b.innings
                )
                SELECT l.*, t.runs, t.wickets, t.legal_balls, first_innings.runs AS first_runs
                FROM latest l
                JOIN totals t ON t.innings = l.innings
                LEFT JOIN totals first_innings ON first_innings.innings = 1
                """, (rs, row) -> State.read(rs), matchId).stream().findFirst();
    }

    private record Position(long seq, int cycle, int innings, int legalBalls, int batter, int partner) {
        static Position open(long seq, int cycle, int innings) {
            return new Position(seq, cycle, innings, 0, 1, 2);
        }
    }

    private record State(Scoreboard score, int firstRuns, int lastOver, int batter, int partner,
                         boolean wicket, boolean changeEnds) {

        static State read(ResultSet rs) throws SQLException {
            var score = new Scoreboard(rs.getString("match_id"), rs.getLong("seq"),
                    rs.getInt("demo_cycle"), rs.getInt("innings"), rs.getInt("runs"),
                    rs.getInt("wickets"), rs.getInt("legal_balls"));

            // Automatic wide/no-ball penalties do not change ends. A sixth legal
            // ball swaps ends again, even if the batters already ran a single.
            int completedRuns = rs.getInt("bat_runs") + rs.getInt("bye_runs") + rs.getInt("leg_bye_runs")
                    + Math.max(0, rs.getInt("wide_runs") - 1);
            boolean overEnded = rs.getBoolean("is_legal") && score.legalBalls() % 6 == 0;
            boolean changeEnds = (completedRuns % 2 == 1) != overEnded;
            return new State(score, rs.getInt("first_runs"), rs.getInt("over_no"), rs.getInt("batter_id"),
                    rs.getInt("non_striker_id"), rs.getBoolean("is_wicket"), changeEnds);
        }

        boolean inningsEnded() {
            boolean wonChase = score.innings() == 2 && score.runs() > firstRuns;
            return score.legalBalls() >= INNINGS_BALLS || score.wickets() >= 10 || wonChase;
        }

        Predictions.Target eligibleOver() {
            // Every persisted delivery starts its over, even when it was not legal.
            if (!inningsEnded() && lastOver + 1 < INNINGS_BALLS / 6) {
                return new Predictions.Target(score.demoCycle(), score.innings(), lastOver + 1);
            }
            return score.innings() == 1
                    ? new Predictions.Target(score.demoCycle(), 2, 0)
                    : new Predictions.Target(score.demoCycle() + 1, 1, 0);
        }

        Position next() {
            long seq = score.seq() + 1;
            if (inningsEnded()) {
                var target = eligibleOver();
                return Position.open(seq, target.cycle(), target.innings());
            }

            // Simulated wickets dismiss the striker. Slots 1 and 2 open each innings.
            int striker = wicket ? score.wickets() + 2 : batter;
            return new Position(seq, score.demoCycle(), score.innings(), score.legalBalls(),
                    changeEnds ? partner : striker, changeEnds ? striker : partner);
        }
    }
}
