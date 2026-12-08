-- Issue #35: per-key payload limits for long agent conversations. A missing
-- row means the gateway's configured default applies; a NULL limit column
-- means that limit is not enforced for the key.
CREATE TABLE api_key_payload_limits (
    api_key_id             UUID PRIMARY KEY REFERENCES api_key(id) ON DELETE CASCADE,
    max_tool_result_bytes  INT,
    max_messages           INT,
    over_limit_action      TEXT NOT NULL DEFAULT 'REJECT' CHECK (over_limit_action IN ('REJECT', 'TRIM')),
    keep_recent_turns      INT NOT NULL DEFAULT 0,
    updated_at             TIMESTAMPTZ NOT NULL DEFAULT now()
);
