-- Lineup slots identify the two batters before the delivery. The V1 single
-- was faced by the first opener, with the second opener at the other end.
ALTER TABLE balls
    ADD COLUMN batter_id INTEGER NOT NULL DEFAULT 1 CHECK (batter_id BETWEEN 1 AND 11),
    ADD COLUMN non_striker_id INTEGER NOT NULL DEFAULT 2 CHECK (non_striker_id BETWEEN 1 AND 11),
    ADD COLUMN is_wicket BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT distinct_batters CHECK (batter_id <> non_striker_id);

ALTER TABLE balls
    ALTER COLUMN batter_id DROP DEFAULT,
    ALTER COLUMN non_striker_id DROP DEFAULT;

CREATE INDEX balls_by_innings ON balls (match_id, demo_cycle, innings);
