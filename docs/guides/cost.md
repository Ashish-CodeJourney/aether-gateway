---
title: Cost
description: "Signed cost receipts, attribution per customer and feature, per-customer budgets, cost optimisations and payload limits."
sidebar:
  order: 5
---

Every request is priced from the token usage the provider reports and the price sheet ([Cost model](../design/cost-model.md)). This page covers how to prove, attribute, cap and cut that cost.

## Signed cost and savings receipts

[Beta](feature-status.md#beta) · Unit-tested, signature verification included; no acceptance scenario yet.

A receipt is a signed record of what a request cost, what it would have cost without the gateway, and why. It is off by default: enable it for all keys with `aether.receipts.enabled=true`, or per key with `aether.receipts.keys.<key-id>=true` (or `false` to opt out). See [configuration](/docs/configuration/#receipts). It adds no provider call.

A successful non-streamed `/v1/chat/completions`, `/v1/responses` or `/v1/messages` response carries it in `X-Aether-Receipt` (base64url JSON). With `aether.receipts.in-body=true`, a non-streamed `/v1/chat/completions` body also carries it as `aether.receipt`. Decoded:

```json
{"ab_arm":null,"cache":"miss","cost_saved_usd":"0.018","cost_usd":"0.002","cost_without_gateway_usd":"0.020",
 "fallback_used":false,"optimizations_applied":["tier"],"receipt_id":"rcpt_6f1c...","requested_model":"smart",
 "route_alias":"smart","served_model":"small-model","tier":"cheap","tokens_saved":0,
 "signature":"m2Vh...","signing_key_id":"2026-06"}
```

| Field | Meaning |
|---|---|
| `cost_usd` | What the request cost (`X-Aether-Cost-USD`; `0` for a cache hit) |
| `cost_without_gateway_usd` | Same usage priced at the primary model of the requested route, with no gateway cache or tiering: the strong tier of a [tiered route](routing.md#cost-aware-tiered-routing), the serving arm of an [A/B route](routing.md#ab-traffic-split-between-routes). Provider prompt-cache tokens are priced at that model's cache rates (not a gateway saving); trimmed tokens are added back as input. Never less than `cost_usd`; equal when the model is unpriced |
| `cost_saved_usd` | `cost_without_gateway_usd - cost_usd` |
| `tokens_saved` | Tokens no provider billed: a cache hit's prompt and completion tokens, plus input removed by [payload trimming](#payload-limits-for-long-agent-conversations) (`X-Aether-Trimmed-Bytes / 4`) |
| `requested_model` / `route_alias` / `served_model` | The client's `model`, the route that handled it, the model in the response |
| `tier` / `ab_arm` | Serving tier or A/B arm, or `null` |
| `cache` | `exact`, `semantic` or `miss` (bypass counts as `miss`) |
| `fallback_used` | `true` when more than one provider was tried. It is `false` when the first provider was skipped because it had asked an earlier request [to wait](routing.md#when-a-provider-says-how-long-to-wait) and the second one served |
| `optimizations_applied` | Sorted: `cache`, `tier` (cheap tier served), `payload_trim`, `pii_redaction`, and each [cost optimisation](#cost-optimisations-output-caps-and-prompt-cleanup) step applied |
| `receipt_id` | `rcpt_<uuid>` |
| `signature` / `signing_key_id` | Ed25519 signature (base64url, no padding) and the signing key's id |

Money is a decimal string so no floating-point formatting enters the signature.

### Verifying a receipt

The signature covers every field except `signature` and `signing_key_id`, keys sorted, no whitespace, `null` for absent values. The decoded header is already in that form: strip the trailing `,"signature":...,"signing_key_id":...` and verify the rest with the public key named by `signing_key_id`.

Public keys are at `GET /.well-known/aether-receipt-keys` (no auth); `public_key` is a base64 X.509 SubjectPublicKeyInfo:

```json
{"keys":[{"key_id":"2026-01","algorithm":"Ed25519","public_key":"MCowBQYDK2VwAyEA...","active":false},
         {"key_id":"2026-06","algorithm":"Ed25519","public_key":"MCowBQYDK2VwAyEA...","active":true}]}
```

To rotate, add a key under `aether.receipts.signing-keys`, point `aether.receipts.active-key-id` at it and keep the old one configured, so old receipts still verify.

The CLI fetches the keys from `--url` / `AETHER_URL` (no admin key needed):

```bash
aether receipt verify "$RECEIPT"            # exit 0: valid
aether receipt verify --json "$RECEIPT"     # {"ok":true,"data":{"valid":true,...}}
```

| Exit | Meaning |
|---|---|
| `0` | Valid |
| `1` | Altered (`INVALID_SIGNATURE`) or signing key not published (`UNKNOWN_SIGNING_KEY`) |
| `2` | Not a signed receipt (`MALFORMED_RECEIPT`) |
| `75` | Gateway unreachable |

### Receipts on streamed responses

A stream has no `X-Aether-Receipt` header. The receipt rides on the final `aether` chunk before `data: [DONE]` as `aether.receipt` (plain JSON, not base64):

```text
data: {"id":"aether-...","object":"chat.completion.chunk","created":1765280000,"model":"small-model","choices":[],
       "usage":{...},"aether":{"cost_usd":0.002,"provider_cache_read_tokens":0,"provider_cache_write_tokens":0,
       "receipt":{"ab_arm":null,"cache":"miss",...,"signature":"m2Vh...","signing_key_id":"2026-06"}}}

data: [DONE]
```

Streamed cache hits get one too. A stream that fails, is cancelled or is blocked has no receipt. `/v1/responses` streams carry it as `response.aether.receipt` on `response.completed`; `/v1/messages` streams as `aether.receipt` on `message_delta`. Pass it (as JSON) to `aether receipt verify`.

### Per-key savings totals

`GET /admin/costs` lists under `keys` each API key's sums over the receipts issued since startup: `receipts`, `costUsd`, `costWithoutGatewayUsd`, `costSavedUsd`, `tokensSaved` (`anonymous` for unauthenticated traffic). Empty while receipts are off; resets on restart.

## Cost attribution per customer and feature

[Beta](feature-status.md#beta) · Since 1.5.0.

Tag requests from a shared API key with the end customer and product feature:

```bash
curl http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer $AETHER_KEY" \
  -H "X-Aether-Customer-Id: acme-corp" \
  -H "X-Aether-Feature-Id: doc-summary" \
  -H "Content-Type: application/json" \
  -d '{"model": "chat", "messages": [{"role": "user", "content": "Summarise this"}]}'
```

- **Headers.** Both optional and independent: 1-128 characters of letters, digits and `. _ : @ -` (trimmed). Anything else is `400 invalid_attribution`, before any provider call. Accepted on `/v1/chat/completions`, `/v1/responses`, `/v1/messages`, `/v1/embeddings`, `POST /v1/batches`, `POST /v1/messages/batches` (billed results keep the creation-time attribution) and MCP tool calls via `/mcp/{server}` (counted as requests, no cost).
- **Request log.** `customer_id` / `feature_id` (`customerId`/`featureId` in `GET /admin/requests`), null when absent.
- **Reports.** `GET /admin/usage?groupBy=customer|feature` or `aether cost report --group-by customer|feature`; add `apiKeyId` (`--key`) to split one key. Untagged requests appear as `unattributed`.
- **Metrics.** Only features: `aether_gateway_feature_requests_total{feature}` and `aether_gateway_feature_cost_usd_total{feature}`. Customer ids stay out of metrics (unbounded); use the request log.

### Per-customer monthly budgets

[Beta](feature-status.md#beta) · New in 1.6.0.

Cap each end customer's spend through a key per UTC month, with a default and overrides:

```bash
curl -X PUT http://localhost:8080/admin/api-keys/$KEY_ID/customer-budgets \
  -H "Authorization: Bearer $AETHER_ADMIN_TOKEN" -H "Content-Type: application/json" \
  -d '{"default_monthly_usd": 25, "overrides": {"acme-corp": 500, "trial-user-7": 0}}'
# or: aether keys customer-budgets $KEY_ID --default 25 --customer acme-corp=500 --customer trial-user-7=0
```

- **Enforcement.** A request whose `X-Aether-Customer-Id` is at or over budget gets `429 customer_budget_exceeded` after the key's quota check and before the cache or any provider; the key's reservation is released. Other customers are unaffected.
- **Reservation.** A chat request reserves its estimated cost (pessimistic token estimate at the route's primary model) while in flight, so concurrent requests can't jointly overrun; it is replaced by the actual cost afterwards. Unpriced models reserve $0 but still stop at the budget. Embeddings reserve nothing and are admitted while under budget. A batch is refused at `POST /v1/batches` once at budget, and counted when it settles.
- **Who is limited.** Only requests sending `X-Aether-Customer-Id` on a key with budgets. No override uses the default; no default means unlimited.
- **Storage.** Budgets live in Postgres or SQLite. Spend lives in Redis (full mode) or process memory (lite); lite with `AETHER_LITE_DATA_DIR` rebuilds month-to-date spend from the request log at startup, otherwise it restarts at $0. Rows still [queued](observability.md#request-log-delivery) when the process is killed or crashes are missing from that sum: normally the last tenth of a second, up to the whole queue if the data file could not be written.
- `GET .../customer-budgets` returns the budgets; `PUT` replaces them (`{"overrides": {}}` clears all). Spend per customer: `GET /admin/usage?groupBy=customer&apiKeyId=...`.

## Payload limits for long agent conversations

[Beta](feature-status.md#beta) · Completed in 1.6.0.

Bound how large an agent conversation may grow, per API key, on `POST /v1/chat/completions`, `/v1/messages` and `/v1/responses` (not embeddings), via `PUT /admin/api-keys/{id}/payload-limits`:

```json
{"max_tool_result_bytes": 65536, "max_image_bytes": 2000000, "max_messages": 60, "action": "trim", "keep_recent_turns": 3}
```

| Field | Meaning |
|---|---|
| `max_tool_result_bytes` | Largest single `role: "tool"` content, UTF-8 bytes. `null` = no limit |
| `max_image_bytes` | Total decoded bytes of inline (base64 data URL) images per request; URL images and PDFs don't count. `null` = no limit |
| `max_messages` | Most messages per request, up to `aether.payload-limits.hard-max-messages` (default 1000). `null` = 100 |
| `action` | `reject` (default) or `trim` |
| `keep_recent_turns` | In `trim` mode, most recent user turns left intact (default `0`) |

- **`reject`**: over any limit is `413` before quota is reserved, title `tool_result_too_large`, `images_too_large` or `too_many_messages`.
- **`trim`**: tool results older than the last `keep_recent_turns` user turns become `[trimmed by gateway: N bytes]` (when shorter); if `max_image_bytes` is set, inline images in those messages are removed and `[image trimmed by gateway: N bytes]` appended. The response carries `X-Aether-Trimmed-Bytes` (also `aether_gateway_payload_trimmed_bytes_total`). Anything still over a limit gets `413` as in reject mode.
- Trimming runs before the cache key is computed ([cache correctness](../design/cache-correctness.md#payload-trimming-and-the-cache-key)).

Keys without a stored value, and anonymous traffic, use the gateway-wide `aether.payload-limits.default.*` ([configuration](../configuration.md)); with nothing configured only the 100-message ceiling applies. Lite mode keeps per-key limits in memory, so set them again after a restart or use the default.

## Cost optimisations: output caps and prompt cleanup

[Beta](feature-status.md#beta) · Unit-tested only.

A route can opt in to rewrites that cut cost without changing meaning. All steps are off by default.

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

| Step | Does | Never touches |
|---|---|---|
| `output_cap` | Sets `max_tokens` when absent | A client-set `max_tokens` |
| `whitespace` | In system/user/assistant text: collapses space/tab runs, drops trailing spaces, at most one blank line in a row | ```` ``` ```` code fences (an unclosed fence protects the rest), leading indentation, tool results and tool-call arguments |
| `dedupe_system` | Drops a system message identical to an earlier one | Anything not an exact duplicate |
| `compact_tool_schemas` | For tools above the threshold, removes `description` and `examples` throughout `parameters` | Tool name and description, `strict`, structural keywords; a parameter named `description` |

- An unknown key fails `routing.yaml` validation.
- Steps run in the order above, after PII screening and payload limits, before the cache key, and before any provider adapter, so every provider sees the same request.
- Applied steps are listed in `X-Aether-Optimisations` and counted in `aether_gateway_optimisations_applied_total`, with estimated prompt tokens saved in `aether_gateway_optimisation_tokens_saved_total`.
- Applies to `POST /v1/chat/completions`, streamed or not, on chain routes; a tiered or A/B route uses the `optimise:` block of the route it picked.
