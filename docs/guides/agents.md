---
title: Agents
description: "Agent sessions with per-run budgets and step ceilings, and the MCP gateway."
sidebar:
  order: 7
---

Guard multi-call agent runs with session caps and per-run budgets, and give agents governed access to remote MCP servers.

## Agent sessions and runaway guards

[Stable](feature-status.md#stable)

Mark every call of one task with the same session id:

```bash
curl http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer $AETHER_KEY" \
  -H "X-Aether-Session-Id: support-ticket-4711" \
  -H "Content-Type: application/json" \
  -d '{"model": "mock", "messages": [{"role": "user", "content": "next step?"}]}'
```

The id is 1-128 characters of letters, digits, `.`, `_`, `:` or `-` (else `400 invalid_session_id`). Each request is logged with its session id and the tool-call names in its messages; the response carries `X-Aether-Session-Cost-USD`, the running total.

An operator caps sessions per API key with `PUT /admin/api-keys/{id}/session-limits`, body `{"max_spend_usd": 2.5, "max_turns": 40, "max_tokens": 200000, "tool_loop_threshold": 4}` (omit or `null` = no cap). A turn is refused once a cap is *already* reached, so the turn that crosses it completes.

| Rejection (HTTP 429, `title`) | When |
|---|---|
| `session_budget_exceeded` | Spend reached `max_spend_usd`, or tokens reached `max_tokens` |
| `session_turn_limit` | `max_turns` turns already made |
| `tool_loop_detected` | The same tool call (name and arguments, ignoring key order and whitespace) appears `tool_loop_threshold` or more times. Default `AETHER_SESSION_TOOL_LOOP_THRESHOLD` (5); `0` turns it off |
| `session_store_unavailable` | Redis unreachable. Session guards fail closed (ADR-005) |

- Totals are checked and counted atomically, so concurrent turns cannot overshoot `max_turns`. They expire 24 hours after the last turn.
- A rejected turn is not counted, nor one later refused by the key's quota.
- Without an API key a session id is for tracing only; caps are per key. Give agents their own key.
- Rejections increment `aether_gateway_session_rejections_total{reason=...}`.

### Per-run budget and step ceiling

A caller can limit its own run, with no admin change, by sending these with `X-Aether-Session-Id` and an API key:

```bash
curl http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer $AETHER_KEY" \
  -H "X-Aether-Session-Id: support-ticket-4711" \
  -H "X-Aether-Run-Budget-USD: 0.50" \
  -H "X-Aether-Run-Max-Steps: 40" \
  ...
```

- The session's first request fixes the limits. Later requests may omit them or send lower values (tighten); higher values are ignored.
- Run limits only tighten the key's caps: effective spend cap = min(`max_spend_usd`, run budget); turn cap = min(`max_turns`, steps). A step is a turn.
- Over the limit, the turn is refused with `429` before any provider call: `run_budget_exceeded` or `run_step_limit` (the session code when a key cap was hit). The crossing turn completes; counting is atomic.
- Responses carry `X-Aether-Run-Budget-Remaining-USD` and `X-Aether-Run-Steps-Remaining` (never below zero). On a streamed turn the budget is the remainder before the turn.
- A malformed or non-positive value, or run headers without a session id: `400 invalid_run_limits`. Keyless requests carry no run limits.
- Same for every provider and for `/v1/messages` and `/v1/responses`.

## MCP gateway

[Beta](feature-status.md#beta) · Tested against a stub MCP server, not third-party servers.

Register a remote MCP server once, then point MCP clients at `/mcp/{server}` with `Authorization: Bearer <aether key>`. Streamable HTTP transport (MCP 2025-06-18): `POST` JSON-RPC, reply as JSON or SSE; `DELETE` ends a session; `GET` is 405. `Mcp-Session-Id` and `MCP-Protocol-Version` pass through. The console's **MCP** tab registers and removes servers, edits each key's grants and rate limit, and shows the recent tool-call audit. Design: ADR-014.

| Topic | Behaviour |
|---|---|
| Credentials | `credential_env` names an environment variable read at call time and sent upstream as a bearer token. Never stored; missing variable = 502 |
| Access | Deny by default. Without a grant the server is a 404; `tools/list` shows only granted tools; other `tools/call`s get JSON-RPC `-32602`, never forwarded |
| Internal servers | Private-address URLs are rejected at registration unless the host is in `aether.mcp.allowed-internal-hosts` (comma-separated, case-insensitive) |
| Rate limit | `tool_calls_per_minute` per key, across servers, per calendar minute. Over it: HTTP 429, `Retry-After`, JSON-RPC `-32029`, audited `rate_limited`. Only `tools/call` counts. Shared via Redis in full mode, in memory in lite mode |
| Response size | `tools/call` and `tools/list` responses are buffered up to `aether.mcp.max-response-bytes` (default 10 MiB); larger is HTTP 502, JSON-RPC `-32603`, audited `response_too_large`. So SSE progress events arrive with the result. Other methods stream |
| PII screening | Opt-in, `aether.mcp.pii-screening=true`, using the key's [PII policy](security.md#pii-redaction). `redact`/`mask`: personal data in argument strings and results becomes placeholders like `[EMAIL_1]` (not restored). `block`: such a call gets `-32602`, such a result `-32603`, audited `pii_blocked`. Counted in `aether_gateway_pii_detections_total` |
| Audit | Every `tools/call`: key, server, tool, SHA-256 of arguments, duration, outcome (`ok`, `tool_error`, `denied`, `upstream_error`, `rate_limited`, `response_too_large`, `pii_blocked`) at `GET /admin/mcp/tool-calls`; also in the session timeline when `X-Aether-Session-Id` is sent. Metrics `aether_gateway_mcp_tool_calls_total`, `aether_gateway_mcp_tool_call_duration` |
