-- Issue #29: one row per mirrored (shadow) request: the candidate route's
-- outcome, latency, tokens, cost and output beside the primary's latency and
-- output, plus the optional judge score. Shadow spend is summed from here for
-- the per-route daily shadow budget; it is never charged to the caller's key.
CREATE TABLE shadow_record (
    sequence           BIGSERIAL PRIMARY KEY,
    id                 UUID NOT NULL UNIQUE,
    route_alias        TEXT NOT NULL,
    candidate_route    TEXT NOT NULL,
    api_key_id         TEXT,
    status             TEXT NOT NULL,
    error_code         TEXT,
    primary_latency_ms INTEGER NOT NULL,
    latency_ms         INTEGER NOT NULL,
    input_tokens       INTEGER NOT NULL,
    output_tokens      INTEGER NOT NULL,
    cost_usd           NUMERIC(18, 9) NOT NULL,
    primary_output     TEXT,
    output             TEXT,
    judge_score        INTEGER,
    judge_cost_usd     NUMERIC(18, 9) NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL
);

CREATE INDEX shadow_record_route_created ON shadow_record (route_alias, created_at);
