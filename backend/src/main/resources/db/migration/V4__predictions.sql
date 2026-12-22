CREATE TABLE predictions (
    match_id TEXT NOT NULL REFERENCES matches(id),
    demo_cycle INTEGER NOT NULL CHECK (demo_cycle > 0),
    innings INTEGER NOT NULL CHECK (innings IN (1, 2)),
    over_no INTEGER NOT NULL CHECK (over_no BETWEEN 0 AND 19),
    user_id UUID NOT NULL REFERENCES users(id),
    bucket TEXT NOT NULL CHECK (bucket IN ('0-5', '6-10', '11+')),
    status TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'scored', 'void')),
    over_runs INTEGER CHECK (over_runs >= 0),
    CHECK ((status = 'scored') = (over_runs IS NOT NULL)),

    -- One award per prediction. Only the middle bucket touches both others.
    points SMALLINT GENERATED ALWAYS AS (
        CASE
            WHEN over_runs IS NULL THEN NULL
            WHEN (bucket = '0-5' AND over_runs <= 5)
              OR (bucket = '6-10' AND over_runs BETWEEN 6 AND 10)
              OR (bucket = '11+' AND over_runs >= 11) THEN 10
            WHEN bucket = '6-10' OR over_runs BETWEEN 6 AND 10 THEN 3
            ELSE 0
        END
    ) STORED,
    PRIMARY KEY (match_id, demo_cycle, innings, over_no, user_id)
);
