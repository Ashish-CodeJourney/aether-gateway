---
title: "API contract"
---

Covers every endpoint, header, and error envelope shape the gateway
exposes. The mock provider speaks the same OpenAI wire format on its own
side, one layer further out, so the gateway can be exercised end to end
without a real provider. For worked examples, see the
[API guide](../guides/api.md).

## Authentication

Gateway requests (`/v1/*`) carry `Authorization: Bearer <key>` (`/v1/messages` also accepts `x-api-key: <key>`). Gateway
keys are `aeth_...`-prefixed tenant keys (F9.1: stored as salted hashes,
`key_prefix` is the only plaintext fragment retained for display). A
request without a valid key is rejected with `401` unless the operator
sets `AETHER_SECURITY_ALLOW_ANONYMOUS=true`.

Admin requests (`/admin/*`) carry `X-Aether-Admin-Key: <key>` instead, a
separate key space from gateway API keys (F8.5). Admin auth is
fail-closed: if no admin key is configured, every admin request is
rejected.

## Gateway endpoints (OpenAI-compatible)

### `POST /v1/chat/completions`

Request body: OpenAI chat completions shape (`model`, `messages`,
standard sampling parameters, `tools` / `tool_choice` for tool calling)
plus one gateway-specific optional field, `variables`, used to fill in a
prompt referenced through `X-Aether-Prompt`. `model` is a route alias
from `routing.yaml`.

`stream: true` returns `text/event-stream`, chunk-relayed with no
intermediate buffering (F1.3); a client disconnect cancels the upstream
call. `stream: false` (or omitted) returns a single JSON response.
Tool calls come back in OpenAI's `tool_calls` shape, streamed or not.

A stream fails over like a non-streaming request until its first chunk
(see [Routing policy](./routing-policy.md)), so its response status and
`X-Aether-Provider` / `X-Aether-Attempts` / `X-Aether-Failover-Chain`
headers are only sent once a provider has produced a chunk or every
attempt has failed. A failure before the first chunk is answered with the
usual error envelope (`502 no_healthy_provider` when every chain member
failed, `504 provider_timeout` when the request ran out of
[time](../guides/routing.md#timeouts)); a failure after it ends the stream with a final
`data: {"error": {...}}` event and no `[DONE]`. That event names what
went wrong upstream, for example `provider_connection_lost` when the
provider's connection dropped
([the codes](../guides/routing.md#which-failures-fail-over)). Token usage for a stream
is the usage the provider reports at the end of it.

A stream that completes normally ends with a cost summary chunk just
before `[DONE]`: a `chat.completion.chunk` with `choices: []`, the
provider's final `usage` repeated (when it reported one), and a vendor
`aether` object - `cost_usd`, `session_cost_usd` (only for a request in a
session), `provider_cache_read_tokens` and `provider_cache_write_tokens`.
These are the values the `X-Aether-Cost-USD`,
`X-Aether-Session-Cost-USD` and `X-Aether-Provider-Cache-*-Tokens`
headers carry on a non-streamed response, which a stream cannot send
because its headers precede the provider's usage. The cost is computed
from the provider's final usage before the chunk is written. The chunk
uses no SSE `event:` name: the OpenAI Python SDK treats a named event
other than `error`/`thread.*` as a different payload shape, while unknown
JSON fields on an ordinary chunk are kept as extras (Python) or passed
through (JS), so the official SDKs keep working unchanged. A stream that
fails or is cancelled has no summary chunk.

A client that disconnects, before any answer or in the middle of a
stream, has its request logged as `CANCELLED` with the code
`request_cancelled` (the `499` of the
[routing guide](../guides/routing.md#timeouts)). Its quota
reservation, concurrency slot and customer-budget hold are
[given back](../guides/api.md#requests-that-end-early) at once. A request
that is cut because the gateway stops ends in the same way, but with the
code `gateway_shutdown`: its row says `CANCELLED`, its connection closes,
and it gets no answer, or no more of the stream it was reading.

Rows reach the request log in the background, usually within a fraction
of a second, and are
[best effort](../guides/observability.md#request-log-delivery): lost rows
are counted, and the quota counters decide what a key was charged.

### `POST /v1/responses` (OpenAI Responses API)

Stateless subset of OpenAI's Responses API, translated into the chat
pipeline like `/v1/messages`: `input`, `instructions`, function tools,
`tool_choice`, sampling, `max_output_tokens`, `reasoning.effort` and
streaming events (the streamed cost summary is set on the final
`response.completed` / `response.incomplete` event's `response.aether`). `store: true`, `previous_response_id` and hosted tools
are refused with `400`. Errors use OpenAI's `{"error": {...}}` shape. See
the [Usage guide](../guides/api.md#openai-responses-api).

### `POST /v1/messages` (Anthropic-compatible)

Anthropic Messages API request and response shape, including SSE
streaming (`message_start`, `ping`, `content_block_start`,
`content_block_delta`, `content_block_stop`, `message_delta`,
`message_stop`, `error`); the streamed cost summary is set on
`message_delta` as a vendor `aether` field. Authenticated with `x-api-key` or
`Authorization: Bearer`. Translated into the same internal request as
`/v1/chat/completions`, so routing, failover, quotas, caching and every
`X-Aether-*` response header apply unchanged. Errors use Anthropic's
`{"type":"error","error":{"type","message"}}` shape instead of the RFC
9457 envelope, including the `400` `invalid_request_error` returned for a
request body that is missing or is not valid JSON. `/v1/chat/completions`
keeps its own error format for the same input. See the
[Usage guide](../guides/api.md#anthropic-messages-api).

### `POST /v1/messages/count_tokens`

Returns `{"input_tokens": n}`. The count comes from the first healthy
chain member whose provider has a counting API (Anthropic, Gemini,
Vertex Gemini, Bedrock Anthropic); otherwise it is the gateway's own
estimate. `X-Aether-Token-Count: provider|estimate` says which, and
`X-Aether-Provider` names the counting provider. Counts toward the key's
request rate limit (`429` when exceeded) but reserves zero tokens.
See the [Usage guide](../guides/api.md#anthropic-messages-api).

### `GET /v1/models`

Returns models aggregated across configured providers. Each entry
includes a `status` field, `"healthy"` or `"degraded"`, reflecting
current provider adapter/breaker health.

### `POST /v1/embeddings`

OpenAI embeddings shape (`model`, `input`, `encoding_format`,
`dimensions`), routed through the same authentication, quota and
failover chain as chat. Embeddings are never cached. Responses carry
`X-Aether-Provider`, `X-Aether-Attempts`, `X-Aether-Cost-USD` and
`X-Aether-Quota-Remaining`. See the
[Providers guide](../guides/providers.md) for the supported providers.

### Batch API: `POST /v1/files`, `POST /v1/batches`, `GET /v1/batches`, `GET /v1/batches/{id}`, `POST /v1/batches/{id}/cancel`, `GET /v1/files/{id}/content`; `POST /v1/messages/batches`, `GET /v1/messages/batches`, `GET /v1/messages/batches/{id}`, `POST /v1/messages/batches/{id}/cancel`, `GET /v1/messages/batches/{id}/results`

OpenAI's batch API. Uploaded JSONL names a route alias in every line's
`body.model`; the gateway pins the batch to the first provider in that
route with a batch API, rewrites the model, and hands out its own file
and batch ids, owned by the uploading API key (any other key gets
`404`). The estimated tokens are reserved when the batch is created
(`429 budget_exceeded` when they do not fit) and settled once, at batch
prices, when the batch ends. The Message Batches endpoints translate
Anthropic requests and results over the same pipeline. See the
[Usage guide](../guides/api.md#batch-api).

## Custom request headers

| Header | Effect |
|---|---|
| `X-Aether-No-Cache` | Skip the cache for this request: no lookup and no write-back. Presence is what counts, whatever the value |
| `X-Aether-Cache-Threshold` | Per-request stricter similarity threshold (between the route's threshold and 1.0, else `400 invalid_request`) |
| `X-Aether-Prompt` | `name@alias` or `name@version` from the prompt registry |
| `X-Aether-Strict-Parameters` | `true`: refuse the request (`400 unsupported_parameter`) rather than have a provider ignore one of its parameters or change its value. Default `false` |

## Response headers

| Header | Meaning |
|---|---|
| `X-Aether-Cache` | `MISS` \| `EXACT_HIT` \| `SEMANTIC_HIT` \| `BYPASS` |
| `X-Aether-Similarity` | Cosine score when semantically hit |
| `X-Aether-Provider` | Provider that actually served the request |
| `X-Aether-Attempts` | Calls made to providers for the request, retries and failovers included; `0` when none was ([attempt counts](../guides/routing.md#attempt-counts)) |
| `X-Aether-Failover-Chain` | Every provider tried, in the order they were tried, comma-separated (absent when there is nothing to report). A provider the request came back to is listed twice; one skipped because it had asked an earlier request to wait, and never called for this one, is not listed; one skipped for an open circuit, a full bulkhead or missing credentials is |
| `X-Aether-Ignored-Parameters` | Request parameters that did not reach the provider that answered, comma-separated (absent when there are none). See [the rule](../guides/api.md#sampling-and-output-length) |
| `X-Aether-Cost-USD` | Cost of this request; `0` for a cache hit, absent on a streamed miss (whose final chunk carries `aether.cost_usd`) |
| `X-Aether-Quota-Remaining` | Tokens remaining this budget period |
| `X-Aether-Prompt-Version` | Prompt version that served the request, when one was referenced |
| `Retry-After` | Only on `502 no_healthy_provider`, on every endpoint and before a stream's first chunk, when at least one provider asked for a wait and none failed in a passing way (`5xx`, `429`, timeout, lost connection) without asking for one: whole seconds, rounded up, until the first of the tried providers asked to be [called again](../guides/routing.md#when-a-provider-says-how-long-to-wait). Never sent on a success |

## Error envelope

Error responses follow the RFC 9457 problem-details shape:

```json
{
  "type": "https://aether.dev/problems/quota_exceeded",
  "title": "budget_exceeded",
  "status": 429,
  "detail": "Quota exceeded: budget_exceeded",
  "instance": "/v1/chat/completions"
}
```

`/v1/embeddings` errors keep these fields and add OpenAI's `error` object
(`message`, `type`, `param`, `code`), so SDKs surface a real message.

| Status | Condition |
|---|---|
| 400 | `content_filtered`: the provider's content filter [blocked the request or its answer](../guides/routing.md#when-a-provider-blocks-content). Also a malformed request (empty `messages`, unsupported `role`, invalid `X-Aether-Cache-Threshold`, prompt variable validation failure) |
| 401 | Missing or invalid API key (gateway) or admin key (admin endpoints). Also `provider_credentials_missing`: the last provider in the chain has no credentials configured on the gateway; and, as `401` or `403`, `provider_auth_failed`: the caller's [own provider key](../guides/security.md#bring-your-own-provider-key) was refused |
| 404 | Reference to a prompt, version or alias that does not exist |
| 429 | Rate limit or budget exceeded |
| 500 | `internal_error`: something unexpected went wrong in the gateway or in a custom provider type. The message says no more; the cause is in the gateway's log |
| 502 | Every provider in the requested model's chain is currently unavailable |
| 504 | `provider_timeout`: the request ran out of its time budget, or the last provider tried did not answer within its [limit](../guides/routing.md#timeouts) |

A per-key 429 has `type` `.../quota_exceeded` and names the reason in
`title`: `rps_exceeded` or `concurrency_exceeded` (retry shortly),
`budget_exceeded` (monthly budget, will keep failing until the next
period) or `quota_store_unavailable` (quota is fail-closed when Redis is
unreachable). It also carries `X-Aether-Quota-Remaining`. An anonymous
request over its per-IP limit gets `type` `.../ip_rate_limited`.

## Admin endpoints

```
POST   /admin/api-keys
GET    /admin/api-keys
PATCH  /admin/api-keys/{id}
DELETE /admin/api-keys/{id}
GET    /admin/api-keys/{id}/pii-policy
PUT    /admin/api-keys/{id}/pii-policy   {"mode": "off|redact|mask|block", "categories": ["EMAIL", ...]}

GET    /admin/routes
POST   /admin/routes/reload

POST   /admin/cost-model/reload

GET    /admin/providers/health
GET    /admin/providers/{name}/breaker

GET    /admin/cache/stats
DELETE /admin/cache?namespace=&prefix=

GET    /admin/usage?from=&to=&groupBy=key|provider|model|route
GET    /admin/requests

POST   /admin/prompts
POST   /admin/prompts/{name}/versions
PUT    /admin/prompts/{name}/aliases/{alias}
```

The operator console (`console/`) is a UI over these same endpoints.
