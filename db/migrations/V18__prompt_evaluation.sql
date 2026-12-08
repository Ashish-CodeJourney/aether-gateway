-- Issue #30: golden-case suites per prompt and stored evaluation runs.
CREATE TABLE prompt_eval_suite (
    prompt_name   TEXT PRIMARY KEY,
    cases         JSONB NOT NULL,              -- [{name, variables, type, value}]
    gate_required BOOLEAN NOT NULL DEFAULT false,
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE prompt_eval_run (
    sequence    BIGSERIAL PRIMARY KEY,
    id          TEXT NOT NULL UNIQUE,
    prompt_name TEXT NOT NULL,
    version     INT NOT NULL,
    model       TEXT NOT NULL,
    min_score   DOUBLE PRECISION NOT NULL,
    results     JSONB NOT NULL,                -- per case: passed, output, failure, latency, cost, tokens
    created_at  TIMESTAMPTZ NOT NULL
);

CREATE INDEX prompt_eval_run_version ON prompt_eval_run (prompt_name, version, sequence DESC);
