-- MCP gateway (issue #27): per-key limit on tool calls per minute.
-- NULL means the key's tool calls are not rate limited.
ALTER TABLE api_key ADD COLUMN mcp_tool_calls_per_minute INTEGER;
