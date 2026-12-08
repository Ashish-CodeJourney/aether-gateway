-- Issue #26: batch jobs proxied to a provider's batch API. The gateway
-- hands out its own file and batch ids and maps them to the provider's,
-- so every file and batch is owned by exactly one API key and pinned to
-- one provider. usage_claimed makes billing a results file idempotent.
-- api_key_id is TEXT, not a UUID foreign key: keys may be configured
-- outside the api_key table (anonymous and bootstrap keys).
CREATE TABLE batch_file (
    id               TEXT PRIMARY KEY,
    api_key_id       TEXT NOT NULL,
    provider         TEXT NOT NULL,
    provider_file_id TEXT NOT NULL,
    purpose          TEXT NOT NULL,
    route_alias      TEXT NOT NULL,
    model            TEXT NOT NULL,
    usage_claimed    BOOLEAN NOT NULL DEFAULT FALSE,
    created_at       TIMESTAMPTZ NOT NULL
);

CREATE TABLE batch_job (
    id                TEXT PRIMARY KEY,
    api_key_id        TEXT NOT NULL,
    provider          TEXT NOT NULL,
    provider_batch_id TEXT NOT NULL,
    route_alias       TEXT NOT NULL,
    model             TEXT NOT NULL,
    endpoint          TEXT NOT NULL,
    input_file_id     TEXT NOT NULL,
    output_file_id    TEXT,
    status            TEXT NOT NULL,
    total_count       INT NOT NULL,
    completed_count   INT NOT NULL,
    failed_count      INT NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX ON batch_job (api_key_id, created_at DESC);
