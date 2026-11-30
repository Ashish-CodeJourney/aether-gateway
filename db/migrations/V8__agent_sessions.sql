-- Agent session tracing: a request may carry X-Aether-Session-Id, and
-- the names of the tool calls in its incoming messages are kept so the
-- session timeline can show what the agent was doing turn by turn.
-- Both columns are nullable/empty for requests outside any session.
ALTER TABLE request_log ADD COLUMN session_id TEXT;
ALTER TABLE request_log ADD COLUMN tool_calls TEXT[] NOT NULL DEFAULT '{}';

CREATE INDEX ON request_log (api_key_id, session_id, created_at)
    WHERE session_id IS NOT NULL;

-- Runaway guards: per-key caps on a single session. A missing row, or a
-- NULL column, means that cap is not enforced. The running totals the
-- caps are checked against live in Redis (sess:{keyId}:{sessionId}).
CREATE TABLE api_key_session_limits (
    api_key_id           UUID PRIMARY KEY REFERENCES api_key(id) ON DELETE CASCADE,
    max_spend_usd        NUMERIC(12,6),
    max_turns            BIGINT,
    max_tokens           BIGINT,
    tool_loop_threshold  INT,
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);
