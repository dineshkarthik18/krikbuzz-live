-- A nullable outbox marker written by the existing delivery INSERT. Historical
-- deliveries and deliveries made while generation is disabled have no marker.
ALTER TABLE balls ADD COLUMN commentary_queued_at TIMESTAMPTZ;
CREATE INDEX balls_commentary_queue ON balls (commentary_queued_at)
    WHERE commentary_queued_at IS NOT NULL;

CREATE TABLE ball_commentary (
    match_id TEXT NOT NULL,
    seq BIGINT NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','processing','ready','failed')),
    line TEXT CHECK (char_length(line) BETWEEN 1 AND 300),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 3),
    queued_at TIMESTAMPTZ NOT NULL,
    available_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    lease_id UUID,
    last_error TEXT,
    PRIMARY KEY (match_id, seq),
    FOREIGN KEY (match_id, seq) REFERENCES balls(match_id, seq) ON DELETE CASCADE,
    CHECK ((status = 'ready') = (line IS NOT NULL)),
    CHECK ((status = 'processing') = (lease_id IS NOT NULL))
);

CREATE INDEX commentary_due ON ball_commentary (available_at, queued_at)
    WHERE status IN ('pending','processing');

-- A shared, non-resetting ceiling across worker retries, restarts and Ask.
CREATE TABLE ai_request_usage (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    reserved BIGINT NOT NULL DEFAULT 0 CHECK (reserved >= 0)
);
INSERT INTO ai_request_usage DEFAULT VALUES;
