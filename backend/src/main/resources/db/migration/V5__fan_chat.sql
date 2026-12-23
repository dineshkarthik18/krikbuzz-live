CREATE TABLE chat_messages (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    match_id TEXT NOT NULL REFERENCES matches(id),
    user_id UUID NOT NULL REFERENCES users(id),
    text TEXT NOT NULL CHECK (char_length(text) BETWEEN 1 AND 500 AND text !~ '^[[:space:]]*$'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

CREATE INDEX chat_recent_by_match ON chat_messages (match_id, id DESC);

-- Store request times only, including attempts that fail moderation.
CREATE TABLE chat_rate_limits (
    match_id TEXT NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    attempts TIMESTAMPTZ[] NOT NULL CHECK (cardinality(attempts) BETWEEN 1 AND 5),
    PRIMARY KEY (match_id, user_id)
);
