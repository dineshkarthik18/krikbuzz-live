CREATE TABLE matches (
    id TEXT PRIMARY KEY,
    team_a TEXT NOT NULL,
    team_b TEXT NOT NULL
);

CREATE TABLE balls (
    match_id TEXT NOT NULL REFERENCES matches(id),
    seq BIGINT NOT NULL CHECK (seq > 0),

    demo_cycle INTEGER NOT NULL CHECK (demo_cycle > 0),
    innings INTEGER NOT NULL CHECK (innings > 0),
    over_no INTEGER NOT NULL CHECK (over_no >= 0),
    ball_no INTEGER NOT NULL CHECK (ball_no BETWEEN 1 AND 6),

    bat_runs INTEGER NOT NULL DEFAULT 0 CHECK (bat_runs >= 0),
    wide_runs INTEGER NOT NULL DEFAULT 0 CHECK (wide_runs >= 0),
    no_ball_runs INTEGER NOT NULL DEFAULT 0 CHECK (no_ball_runs >= 0),
    bye_runs INTEGER NOT NULL DEFAULT 0 CHECK (bye_runs >= 0),
    leg_bye_runs INTEGER NOT NULL DEFAULT 0 CHECK (leg_bye_runs >= 0),

    is_legal BOOLEAN GENERATED ALWAYS AS (
        wide_runs = 0 AND no_ball_runs = 0
    ) STORED,

    PRIMARY KEY (match_id, seq),

    CHECK (wide_runs = 0 OR (
        no_ball_runs = 0 AND bat_runs = 0
        AND bye_runs = 0 AND leg_bye_runs = 0
    ))
);

INSERT INTO matches (id, team_a, team_b)
VALUES ('demo', 'India', 'Australia');

INSERT INTO balls (match_id, seq, demo_cycle, innings, over_no, ball_no, bat_runs)
VALUES ('demo', 1, 1, 1, 0, 1, 1);
