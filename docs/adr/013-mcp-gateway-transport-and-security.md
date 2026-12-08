---
title: "ADR-013: MCP gateway transport and security model"
slug: docs/adr/mcp-gateway-transport-and-security
sidebar:
  order: 12
---

## Context

Agents call tools through the Model Context Protocol (MCP). Teams want to
register remote MCP servers once, decide which API keys may use which
tools, and audit every tool call next to their model traffic (issue #27).
The gateway already authenticates API keys, guards outbound URLs against
SSRF and keeps a request log; MCP traffic should reuse those rather than
grow a parallel stack.

## Decision

1. **Transport: Streamable HTTP only.** The gateway speaks the Streamable
   HTTP transport of the MCP specification, revision 2025-06-18. Clients
   `POST` JSON-RPC messages to `/mcp/{server}`; the gateway forwards them
   to the registered upstream URL and relays the answer as
   `application/json` or as a `text/event-stream` (SSE) stream, whichever
   the upstream chose. `DELETE` ends a session and is forwarded. `GET`
   (the optional standalone server-to-client SSE stream) answers 405 with
   an `Allow: POST, DELETE` header, which the specification permits. The
   legacy HTTP+SSE transport and stdio servers are out of scope.
2. **The gateway is a transparent proxy, not an MCP peer.** It does not
   terminate sessions. `Mcp-Session-Id`, `MCP-Protocol-Version`,
   `Accept` and `Last-Event-ID` pass through unchanged; hop-by-hop and
   gateway credentials do not.
3. **Authentication is the Aether API key** (`Authorization: Bearer`).
   A missing or unknown key gets 401 with a JSON-RPC error body. The
   key is never forwarded upstream.
4. **Upstream credentials are referenced, not stored.** A server record
   holds the *name* of an environment variable; the gateway reads it at
   call time and sends it as `Authorization: Bearer` upstream. If the
   variable is unset, the call fails with 502 and a JSON-RPC error
   instead of reaching the upstream unauthenticated.
5. **Upstream URLs pass the existing SSRF check** at registration
   (`ProviderBaseUrlValidator`): every address the host resolves to must
   be public. A rejected URL is a 400 from the admin API.
6. **Per-key allow-lists are deny by default.** A key's grant maps a
   server name to tool names, with `*` meaning every tool. A server the
   key has no grant for is reported as not found (404), so the registry
   is not enumerable. `tools/list` results are filtered in both JSON and
   SSE responses. A `tools/call` for a tool outside the grant is answered
   by the gateway with JSON-RPC error `-32602` and never forwarded.
7. **Every `tools/call` is audited** with key, server, tool, a SHA-256 of
   the canonicalised arguments (never the arguments), duration, outcome
   (`ok`, `tool_error`, `denied`, `upstream_error`) and the
   `X-Aether-Session-Id` if one was sent, in a dedicated `mcp_tool_call`
   table in all three stores. Calls with a session id also land in that
   session's request-log timeline. Metrics:
   `aether_gateway_mcp_tool_calls_total` and
   `aether_gateway_mcp_tool_call_duration`, tagged by server, tool and
   outcome.

## Consequences

- MCP clients point at the gateway with no code change beyond the URL and
  the Aether key.
- Because the SSRF check rejects private addresses, MCP servers on the
  operator's own network cannot be registered yet; an explicit
  operator allow-list for internal hosts is follow-up work.
- Server-initiated messages on a standalone GET stream are not relayed;
  servers that need them must deliver them on the POST response stream.
- Rate limits on tool calls, a response size cap, PII redaction of tool
  arguments and results, and console screens are left to later
  increments of issue #27.
