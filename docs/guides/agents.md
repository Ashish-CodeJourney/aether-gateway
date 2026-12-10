---
title: Agents
description: "Agent sessions with per-run budgets and step ceilings, and the MCP gateway."
sidebar:
  order: 7
---

## Agent sessions and runaway guards

An agent that makes many calls for one task can mark them all with the same session id:

```bash
curl http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer $AETHER_KEY" \
  -H "X-Aether-Session-Id: support-ticket-4711" \
  -H "Content-Type: application/json" \
  -d '{"model": "mock", "messages": [{"role": "user", "content": "next step?"}]}'
```

The id is 1-128 characters of letters, digits, `.`, `_`, `:` or `-`; anything else is rejected with `400 invalid_session_id` before any quota is reserved. Each request is recorded in the request log with its session id and the names of the tool calls in its incoming messages, and the response carries `X-Aether-Session-Cost-USD`, the session's running total.

Per API key, an operator can cap a single session (`PUT /admin/api-keys/{id}/session-limits`, body `{"max_spend_usd": 2.5, "max_turns": 40, "max_tokens": 200000, "tool_loop_threshold": 4}`; omit a field, or send `null`, for no cap). A turn is refused once the session has already reached a cap, so the turn that crosses the spend or token cap still completes and the next one is refused:

| Rejection (HTTP 429, `title` in the body) | When |
|---|---|
| `session_budget_exceeded` | The session's spend has reached `max_spend_usd`, or its tokens have reached `max_tokens` |
| `session_turn_limit` | The session has already made `max_turns` turns |
| `tool_loop_detected` | The incoming messages contain the same tool call (same function name and the same arguments, compared with key order and whitespace ignored) `tool_loop_threshold` or more times. The default is `AETHER_SESSION_TOOL_LOOP_THRESHOLD` (5); `0` turns detection off |
| `session_store_unavailable` | The session store (Redis) cannot be reached. Like quotas, session guards fail closed (ADR-005) |

The running totals are checked and the turn counted in one atomic Redis script, so concurrent turns in one session cannot overshoot `max_turns`. Totals expire 24 hours after a session's last turn. A rejected turn is not counted, and neither is a turn that passed the session check but was then refused by the key's own quota (the turn is given back). Requests without an API key can carry a session id for tracing only: caps and loop detection are per key, and an anonymous request has no key to attach them to, so the per-IP anonymous rate limit is what bounds that traffic. Give agents their own API key if they need session caps. Every rejection increments `aether_gateway_session_rejections_total{reason=...}`.

### Per-run budget and step ceiling

A caller starting one agent run can limit that run itself, without an admin change, by sending these headers together with `X-Aether-Session-Id` and an API key:

```bash
curl http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer $AETHER_KEY" \
  -H "X-Aether-Session-Id: support-ticket-4711" \
  -H "X-Aether-Run-Budget-USD: 0.50" \
  -H "X-Aether-Run-Max-Steps: 40" \
  ...
```

- The first request of a session fixes the run's limits. Later requests may omit the headers (the fixed limits still apply) or send lower values, which tighten them; a higher value is ignored. The limits are stored atomically with the session's totals and expire with them.
- Run limits only tighten the key's own session caps: the effective spend cap is the lower of `max_spend_usd` and the run budget, and the effective turn cap the lower of `max_turns` and the run's steps. A step is a turn.
- A turn is refused with `429` before any provider call once the run has spent its budget (`run_budget_exceeded`) or made its steps (`run_step_limit`). When a key cap is what was reached, the session error code is used instead. Like the session caps, the turn that crosses the budget completes and the next is refused; turns are counted atomically, so concurrent turns cannot overshoot the step ceiling.
- Admitted responses carry `X-Aether-Run-Budget-Remaining-USD` and `X-Aether-Run-Steps-Remaining` (never below zero; each only when that limit is set). On a streamed turn the budget figure is the remainder before the turn, because headers are sent before the provider reports usage.
- A malformed or non-positive value, or run headers without `X-Aether-Session-Id`, is `400 invalid_run_limits`. Requests without an API key carry no run limits, as they carry no session caps. Without the headers nothing changes. This applies identically to every provider and to `/v1/messages` and `/v1/responses`.

## MCP gateway

Register a remote MCP server once and point MCP clients at `/mcp/{server}` with their Aether key as `Authorization: Bearer <key>`. The gateway implements the Streamable HTTP transport (MCP specification 2025-06-18): `POST` JSON-RPC messages and receive JSON or an SSE stream, `DELETE` to end a session; `GET` answers 405. `Mcp-Session-Id` and `MCP-Protocol-Version` pass through unchanged.

- **Credentials** are referenced by environment variable name (`credential_env`); the gateway reads the variable at call time and sends it upstream as a bearer token. The secret is never stored, and a missing variable fails the call with 502.
- **Access** is deny by default. A key sees a server only if it has a grant for it (otherwise 404), `tools/list` shows only granted tools, and a `tools/call` for any other tool is refused with JSON-RPC error `-32602` without reaching the server.
- **Internal servers**: URLs that resolve to private addresses are rejected at registration. List trusted internal hosts in `aether.mcp.allowed-internal-hosts` (comma-separated host names, case-insensitive) to register them anyway; every other host is still SSRF-checked.
- **Rate limits**: `tool_calls_per_minute` on a key's MCP access caps its `tools/call` requests per calendar minute, across all servers. A call over the limit gets HTTP 429, a `Retry-After` header and JSON-RPC error `-32029`, is never forwarded, and is audited as `rate_limited`. Other methods (`tools/list`, `initialize`) are not counted. In full mode the count is kept in Redis, so the limit is shared by every replica; in lite mode it is kept in memory.
- **Response size**: `tools/call` and `tools/list` responses are read whole, up to `aether.mcp.max-response-bytes` (default 10 MiB), before being relayed. A larger response is replaced by HTTP 502 with JSON-RPC error `-32603` and audited as `response_too_large`. Progress events on an SSE tool-call stream therefore reach the client together with the result. Other methods stream through unchanged.
- **PII screening** (opt-in): with `aether.mcp.pii-screening=true`, each key's [PII policy](security.md#pii-redaction) is applied to tool calls. In `redact` and `mask` modes, personal data in string values of the tool arguments is replaced with placeholders such as `[EMAIL_1]` before the call reaches the MCP server, and personal data in the tool result is replaced the same way before it reaches the client (placeholders are not restored). In `block` mode, a call whose arguments contain personal data is refused with JSON-RPC error `-32602` and a result containing personal data is replaced by JSON-RPC error `-32603`; both are audited as `pii_blocked`. Detections count in `aether_gateway_pii_detections_total`.
- **Console**: the MCP tab registers and removes servers, edits each key's grants and rate limit, and shows the recent tool-call audit.
- **Audit**: every `tools/call` is recorded with key, server, tool, a SHA-256 of its arguments, duration and outcome (`ok`, `tool_error`, `denied`, `upstream_error`, `rate_limited`, `response_too_large`, `pii_blocked`), readable at `GET /admin/mcp/tool-calls`. Calls sent with `X-Aether-Session-Id` also appear in that session's timeline. Metrics: `aether_gateway_mcp_tool_calls_total` and `aether_gateway_mcp_tool_call_duration`, tagged by server, tool and outcome.

See ADR-014 for the transport and security model.
