-- MCP gateway (issue #27): remote MCP servers registered once, per-key
-- grants of which servers and tools a key may use, and an audit trail of
-- every tools/call that crossed the gateway.
--
-- credential_env holds the NAME of an environment variable the gateway
-- reads at call time; the secret itself is never stored.
CREATE TABLE mcp_server (
    name            TEXT PRIMARY KEY,
    url             TEXT NOT NULL,
    credential_env  TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- One row per (key, server). tools lists the tool names the key may call
-- on that server; '*' means every tool, an empty array means none (the
-- key may still list tools but sees none). Grants reference servers by
-- name without a foreign key, so a grant may be set before the server is
-- registered and does nothing while the server is absent.
CREATE TABLE api_key_mcp_access (
    api_key_id   UUID NOT NULL REFERENCES api_key(id) ON DELETE CASCADE,
    server_name  TEXT NOT NULL,
    tools        TEXT[] NOT NULL DEFAULT '{}',
    PRIMARY KEY (api_key_id, server_name)
);

-- arguments_sha256 is a hash of the canonicalised tool arguments, never
-- the arguments themselves.
CREATE TABLE mcp_tool_call (
    id                UUID PRIMARY KEY,
    api_key_id        UUID,
    server_name       TEXT NOT NULL,
    tool_name         TEXT NOT NULL,
    arguments_sha256  TEXT NOT NULL,
    duration_ms       BIGINT NOT NULL,
    outcome           TEXT NOT NULL,
    session_id        TEXT,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX ON mcp_tool_call (created_at DESC);
