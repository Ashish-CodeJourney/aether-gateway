---
title: Cost
description: "Signed cost receipts, attribution per customer and feature, per-customer budgets, cost optimisations and payload limits."
sidebar:
  order: 5
---

Every request is priced from the token usage the provider reports and the price sheet (see [Cost model](../design/cost-model.md)). This page covers what you can do with that number.

## Signed cost and savings receipts

A receipt is one signed record of what a request cost, what it would have cost without the gateway, and why. It is off by default; turn it on for every key with `aether.receipts.enabled=true`, or for single keys with `aether.receipts.keys.<key-id>=true` (a key can also opt out with `false`). See [configuration](/docs/configuration/#receipts). Building a receipt adds no provider call: it uses the cost and usage the gateway already computed.

A successful non-streamed `/v1/chat/completions`, `/v1/responses` or `/v1/messages` response carries it in `X-Aether-Receipt` as base64url-encoded JSON. With `aether.receipts.in-body=true`, a non-streamed `/v1/chat/completions` body also carries the same signed JSON as `aether.receipt` (`/v1/responses` and `/v1/messages` keep their own body shapes and carry it in the header only). Decoded:

```json
{"ab_arm":null,"cache":"miss","cost_saved_usd":"0.018","cost_usd":"0.002","cost_without_gateway_usd":"0.020",
 "fallback_used":false,"optimizations_applied":["tier"],"receipt_id":"rcpt_6f1c...","requested_model":"smart",
 "route_alias":"smart","served_model":"small-model","tier":"cheap","tokens_saved":0,
 "signature":"m2Vh...","signing_key_id":"2026-06"}
```

| Field | Meaning |
|---|---|
| `cost_usd` | What the request cost: `X-Aether-Cost-USD`, so `0` for a cache hit |
| `cost_without_gateway_usd` | The same usage priced at the primary model of the route the client asked for, with no gateway cache and no tiering. Provider prompt-cache reads and writes are priced at that model's cache rates, exactly as `cost_usd` prices them: the provider's prompt cache is not a gateway saving. For a [tiered route](routing.md#cost-aware-tiered-routing) that is the strong tier; for an [A/B route](routing.md#ab-traffic-split-between-routes) the arm that served. Tokens payload trimming removed are added back as input tokens on that model. Never less than `cost_usd`; equal to it when the model has no price |
| `cost_saved_usd` | `cost_without_gateway_usd - cost_usd` |
| `tokens_saved` | Tokens no provider was billed for: the prompt and completion tokens of a cache hit, plus the input tokens [payload trimming](#payload-limits-for-long-agent-conversations) removed (`X-Aether-Trimmed-Bytes / 4`, the same 4-bytes-per-token estimate quota reservations use) |
| `requested_model` / `route_alias` / `served_model` | The `model` the client sent, the route that handled it, and the model named in the response |
| `tier` / `ab_arm` | The tier or A/B arm that served, or `null` |
| `cache` | `exact`, `semantic` or `miss` (a bypass counts as `miss`) |
| `fallback_used` | `true` when more than one provider was tried |
| `optimizations_applied` | Sorted names of what changed the cost: `cache`, `tier` (the cheap tier served), `payload_trim`, `pii_redaction`, and each applied [cost optimisation](#cost-optimisations-output-caps-and-prompt-cleanup) step (`output_cap`, `whitespace`, `dedupe_system`, `compact_tool_schemas`) |
| `receipt_id` | Unique id, `rcpt_<uuid>` |
| `signature` / `signing_key_id` | Ed25519 signature (base64url, no padding) and the id of the key that made it |

Money is a decimal string so no floating-point formatting enters the signature.

### Verifying a receipt

The signature covers the receipt's canonical form: every field except `signature` and `signing_key_id`, keys in sorted order, no whitespace, `null` for absent values, strings escaped as JSON. The decoded header is already in that form, so a verifier removes the trailing `,"signature":...,"signing_key_id":...` pair, checks the remaining bytes with the Ed25519 public key named by `signing_key_id`, and fails on any change to any field.

The public keys are at `GET /.well-known/aether-receipt-keys` (no authentication):

```json
{"keys":[{"key_id":"2026-01","algorithm":"Ed25519","public_key":"MCowBQYDK2VwAyEA...","active":false},
         {"key_id":"2026-06","algorithm":"Ed25519","public_key":"MCowBQYDK2VwAyEA...","active":true}]}
```

`public_key` is a base64 X.509 SubjectPublicKeyInfo, which `java.security.KeyFactory`, OpenSSL and most Ed25519 libraries read directly. To rotate, add a new key under `aether.receipts.signing-keys`, point `aether.receipts.active-key-id` at it and keep the old one configured: it stops signing but stays published, so receipts it signed still verify.

With the `aether` CLI, pass the header value (or the decoded JSON); it fetches the published keys from `--url` / `AETHER_URL` and needs no admin key:

```bash
aether receipt verify "$RECEIPT"            # exit 0: valid
aether receipt verify --json "$RECEIPT"     # {"ok":true,"data":{"valid":true,...}}
```

Exit codes: `0` the signature is valid; `1` the receipt was altered (`INVALID_SIGNATURE`) or the gateway does not publish its signing key (`UNKNOWN_SIGNING_KEY`); `2` the input is not a signed receipt (`MALFORMED_RECEIPT`); `75` the gateway is unreachable.

### Adding an optimisation to `optimizations_applied`

Inside `ChatCompletionController.complete`, each request has one `OptimizationsApplied` ledger (`com.aether.gateway.core.domain.receipt`). A step that changes what the request costs calls `optimizations.record("<snake_case_name>")` before the response is built; names are deduplicated and sorted, so recording order does not affect the signature. Document a new name in the table above.

### Receipts on streamed responses

A stream's headers are sent before its cost is known, so a streamed response has no `X-Aether-Receipt` header. Its receipt rides on the final `aether` chunk, the one sent just before `data: [DONE]`, as `aether.receipt`: the same signed JSON object, not base64-encoded:

```text
data: {"id":"aether-...","object":"chat.completion.chunk","created":1765280000,"model":"small-model","choices":[],
       "usage":{...},"aether":{"cost_usd":0.002,"provider_cache_read_tokens":0,"provider_cache_write_tokens":0,
       "receipt":{"ab_arm":null,"cache":"miss",...,"signature":"m2Vh...","signing_key_id":"2026-06"}}}

data: [DONE]
```

A streamed cache hit replays the stored answer and then sends the same final `aether` chunk (cost `0`), so it carries its receipt too. A stream that fails, is cancelled or is blocked mid-way never reaches that chunk and has no receipt; nothing was settled for it to attest to. `/v1/responses` streams carry it on the `response.completed` event as `response.aether.receipt`, and `/v1/messages` streams on the `message_delta` event as `aether.receipt`. Pass `aether.receipt` (as JSON) to `aether receipt verify`.

### Per-key savings totals

`GET /admin/costs` lists, under `keys`, each API key's totals over every receipt the gateway issued since it started: `receipts`, `costUsd`, `costWithoutGatewayUsd`, `costSavedUsd` and `tokensSaved`, exactly the sums of the receipts that key's holder can verify (`anonymous` for unauthenticated traffic). Requests without a receipt are not counted, so the list is empty while receipts are off. Like the `tiering` section it resets on restart.

## Cost attribution per customer and feature

When one API key serves many end customers or product features, tag each request with who and what it is for:

```bash
curl http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer $AETHER_KEY" \
  -H "X-Aether-Customer-Id: acme-corp" \
  -H "X-Aether-Feature-Id: doc-summary" \
  -H "Content-Type: application/json" \
  -d '{"model": "chat", "messages": [{"role": "user", "content": "Summarise this"}]}'
```

- **Headers.** `X-Aether-Customer-Id` and `X-Aether-Feature-Id` are both optional and independent. A value is 1-128 characters of letters, digits and `. _ : @ -` (surrounding whitespace is trimmed). Anything else is refused with `400 invalid_attribution` before any provider is called. They apply to `/v1/chat/completions`, `/v1/responses`, `/v1/messages`, `/v1/embeddings`, `POST /v1/batches` and `POST /v1/messages/batches` (the batch's billed results carry the attribution it was created with) and MCP tool calls through `/mcp/{server}`, whichever provider serves the request.
- **Request log.** Each request records `customer_id` and `feature_id` (`customerId`/`featureId` in `GET /admin/requests`), or null when the header was not sent.
- **Reports.** `GET /admin/usage?groupBy=customer` or `groupBy=feature` (and `aether cost report --group-by customer|feature`) reports cost and tokens per customer or feature. Combine with `apiKeyId` (`--key`) to split one key's spend. Requests sent without the header are reported together as `unattributed`.
- **Metrics.** Feature ids are a bounded set you choose, so each feature-attributed request increments `aether_gateway_feature_requests_total{feature}` and `aether_gateway_feature_cost_usd_total{feature}`. Customer ids can number in the thousands, so they are kept out of metrics: use the request log and the admin API for them.
- **Without the headers** a request behaves exactly as before.

- **MCP tool calls** that carry either header are written to the request log with it (tool calls are free, so they count requests, not cost).

### Per-customer monthly budgets

Cap what each end customer may spend through a key each UTC month, with a default for every customer and overrides for some:

```bash
curl -X PUT http://localhost:8080/admin/api-keys/$KEY_ID/customer-budgets \
  -H "Authorization: Bearer $AETHER_ADMIN_TOKEN" -H "Content-Type: application/json" \
  -d '{"default_monthly_usd": 25, "overrides": {"acme-corp": 500, "trial-user-7": 0}}'
# or: aether keys customer-budgets $KEY_ID --default 25 --customer acme-corp=500 --customer trial-user-7=0
```

- **Enforcement.** A request whose `X-Aether-Customer-Id` is at or over its budget is refused with `429 customer_budget_exceeded` before any provider is called (and before the cache), after the key's own quota; the key's quota reservation is released. Other customers on the same key are unaffected.
- **Atomic reservation.** Like the key's token budget, a chat request reserves its estimated cost (the pessimistic token estimate priced at the route's primary model) while it is in flight, so concurrent requests cannot jointly overrun a budget; the reservation is replaced by the actual cost when the request finishes. Unpriced models reserve $0 and still stop at the budget. Embeddings reserve nothing up front and are admitted while the customer is under budget; a batch is refused at `POST /v1/batches` once the customer is at its budget, and its cost is counted when the batch ends and is settled.
- **Who is limited.** Only requests that send `X-Aether-Customer-Id` on a key with customer budgets. Customers without an override use the default; with no default they are unlimited. Requests without the header are never limited by customer budgets.
- **Where spend lives.** Full mode keeps each customer's monthly spend in Redis (shared by every replica); lite mode keeps it in process memory and, with a data directory (`AETHER_LITE_DATA_DIR`), rebuilds each customer's month-to-date spend from the request log at startup; without one it starts at $0 after a restart. Budgets themselves are stored in Postgres or SQLite.
- `GET /admin/api-keys/{id}/customer-budgets` returns the stored budgets; `PUT` replaces them (`{"overrides": {}}` removes every budget). Use `GET /admin/usage?groupBy=customer&apiKeyId=...` to see what each customer has spent.

## Payload limits for long agent conversations

Agent conversations grow with every tool result and screenshot they carry back. Per API key, an operator can bound them on `POST /v1/chat/completions`, `POST /v1/messages` and `POST /v1/responses`, which share one pipeline (`PUT /admin/api-keys/{id}/payload-limits`). `POST /v1/embeddings` carries no conversation and is not covered:

```json
{"max_tool_result_bytes": 65536, "max_image_bytes": 2000000, "max_messages": 60, "action": "trim", "keep_recent_turns": 3}
```

| Field | Meaning |
|---|---|
| `max_tool_result_bytes` | Largest single tool result (`role: "tool"` message content, in UTF-8 bytes). Omit or `null` for no limit |
| `max_image_bytes` | Most decoded bytes of inline images (base64 `image_url` data URLs) across the whole request. Images given by URL and PDF documents do not count. Omit or `null` for no limit |
| `max_messages` | Most messages one request may carry. May be above 100, up to the gateway-wide hard ceiling `aether.payload-limits.hard-max-messages` (default 1000). Omit or `null` for the standard ceiling of 100 |
| `action` | `reject` (default) or `trim` |
| `keep_recent_turns` | In `trim` mode, how many of the most recent user turns keep their tool results and images intact (default `0`: trim them all) |

In `reject` mode a request over any limit is refused with `413` before any quota is reserved: `title` is `tool_result_too_large`, `images_too_large` or `too_many_messages`. In `trim` mode every tool result older than the last `keep_recent_turns` user turns is replaced with `[trimmed by gateway: N bytes]` (only when that is shorter than the original) and, when the key sets `max_image_bytes`, every inline image in those older messages is removed and `[image trimmed by gateway: N bytes]` is appended to the message text, the request goes on, and the response carries `X-Aether-Trimmed-Bytes`; the total is also counted in `aether_gateway_payload_trimmed_bytes_total`. A limit still broken after trimming (a recent tool result that is too large, recent images over `max_image_bytes`, or too many messages) is refused with `413` as in reject mode. Trimming happens before the cache is consulted, so the cache key is computed on the trimmed request (see [cache correctness](../design/cache-correctness.md#payload-trimming-and-the-cache-key)).

Limits a key has no stored value for come from the gateway-wide default, which also applies to anonymous traffic:

```yaml
aether:
  payload-limits:
    default:
      max-tool-result-bytes: 262144
      max-image-bytes: 5000000
      max-messages: 100
      action: reject       # or trim
      keep-recent-turns: 0
```

(or `AETHER_PAYLOAD_LIMITS_DEFAULT_MAX_TOOL_RESULT_BYTES` and so on). With nothing configured there are no per-key limits. A key or default with no `max_messages` (and anonymous traffic) is held to 100 messages. No key goes above `aether.payload-limits.hard-max-messages` (default `1000`), whatever is stored for it. A request over its message ceiling gets `413` `too_many_messages`. Lite mode keeps per-key payload limits in memory, as it does session caps, so set them again after a restart or use the gateway-wide default.

## Cost optimisations: output caps and prompt cleanup

A route can opt in to request rewrites that cut cost without changing what the request means. Every step is off by default; with no `optimise:` block a request is forwarded exactly as before.

```yaml
routes:
  - alias: chat
    chain:
      - { provider: openai-main, model: gpt-5-mini }
    optimise:
      output_cap: 1024            # max_tokens applied when the client sent none
      whitespace: true            # collapse whitespace runs in prose
      dedupe_system: true         # drop exact duplicate system messages
      compact_tool_schemas: 4096  # strip schema descriptions/examples from tools larger than 4096 bytes (true = 2048)
```

| Step | What it does | What it never touches |
|---|---|---|
| `output_cap` | Sets `max_tokens` when the request has none | A client-set `max_tokens`, even a higher one |
| `whitespace` | In system, user and assistant text, collapses runs of spaces and tabs to one, drops trailing spaces and keeps at most one blank line in a row | Anything inside a ```` ``` ```` code fence (an unclosed fence protects the rest of the message), each line's leading indentation, tool results (`role: "tool"`) and tool-call arguments |
| `dedupe_system` | Drops a system message identical to an earlier one, keeping the first | User and assistant messages, and system messages that differ in any way |
| `compact_tool_schemas` | For a tool definition above the threshold, removes `description` and `examples` from every node of its `parameters` schema | The tool's name, its own description, `strict`, and every structural keyword (`type`, `required`, `enum`, `anyOf`, ...), so tool calls validate the same; a parameter named `description` is kept |

An unknown key in the block fails routing.yaml validation, so a typo is not silently ignored. The steps run in the order above, after PII screening and payload limits and before the cache key is computed, so cached responses are keyed on the optimised request. Each step that changed the request is listed in the `X-Aether-Optimisations` response header and counted in `aether_gateway_optimisations_applied_total`, with an estimate of the prompt tokens it saved in `aether_gateway_optimisation_tokens_saved_total`. The rewrites are provider-neutral: they happen before the request reaches any adapter, so every provider sees the same optimised request. They apply to `POST /v1/chat/completions`, streamed or not, on chain routes (a tiered or A/B route uses the `optimise:` block of the route it picked).
