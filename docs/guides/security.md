---
title: Security
description: "Authentication, IP allowlists, spend anomaly alerts, stored and cloud provider credentials, PII redaction, tool-result screening, canary tokens and policy rules."
sidebar:
  order: 6
---

## Authentication

An `Authorization: Bearer <api-key>` header attaches the request to a real API key - its own rate limit, concurrency cap, and monthly token budget apply, and usage is attributed to it in the request log and cost dashboard.

Real API keys are created via the [admin API](admin-api.md) and are stored as salted hashes, never plaintext.

A request with no `Authorization` header - or one that doesn't resolve to a real key - is **rejected with `401 unauthenticated` by default**. Such a request is unmetered, charged to no budget, and served using the operator's own provider credentials, so a gateway reachable beyond localhost would otherwise be an open proxy to whatever those credentials can buy. An unrecognised key is treated identically to no key at all, so the endpoint can't be used to probe which keys exist.

Setting `AETHER_SECURITY_ALLOW_ANONYMOUS=true` opts back in: anonymous requests are then served unmetered against any per-key budget, but rate-limited per source IP address so one anonymous client can't exhaust the gateway. The Docker Compose stack and the acceptance suite both enable it, since neither has real credentials to protect; the Kubernetes manifests deliberately leave it off.

## Per-key IP allowlists

A key can be limited to the networks it was issued for, so a leaked key is useless anywhere else (`PUT /admin/api-keys/{id}/ip-allowlist`, or `aether keys allowlist <id> --ip 10.0.0.0/8 --ip 203.0.113.9`):

```json
{"allowed_ips": ["10.0.0.0/8", "2001:db8::/32", "203.0.113.9"]}
```

Entries are single IPv4 or IPv6 addresses or CIDR blocks; host names are rejected with 400. An empty list (or `aether keys allowlist <id> --clear`) removes the restriction, and a key with no list may be used from any address.

The check runs right after the key is looked up, before policies, quota and any provider call. A request from any other address is refused with `403` and `title` `ip_not_allowed` (on the MCP gateway, a JSON-RPC error with code `-32003`). It applies to every endpoint that takes an API key: `/v1/chat/completions`, `/v1/messages`, `/v1/responses`, `/v1/embeddings`, the batch and file endpoints,, `/v1/messages/count_tokens` and `/mcp/{server}`. Every provider is treated the same, since the check happens before routing.

Each refusal is counted in `aether_gateway_key_refusals_total{reason="ip_not_allowed"}` and written to the request log against the key, with status `IP_NOT_ALLOWED` and error code `ip_not_allowed`, so repeated attempts from a leaked key show up in `GET /admin/requests` and on dashboards.

**Client address.** By default the gateway uses the address of the connection itself and ignores `X-Forwarded-For` and `Forwarded`, which the caller controls. Behind a load balancer or reverse proxy, list the proxies in `aether.security.trusted-proxies` (`AETHER_SECURITY_TRUSTED_PROXIES`, comma-separated addresses or CIDR blocks). Only a connection from a trusted proxy has its forwarding header believed, and the client is the rightmost hop in it that is not itself a trusted proxy, so a value the caller prepends is ignored. The standard RFC 7239 `Forwarded` header (`Forwarded: for=203.0.113.9;proto=https, for="[2001:db8::1]:4711"`) is read the same way, using each element's `for=` node with quotes, ports and IPv6 brackets removed; when a proxy sends both headers, `Forwarded` wins. The same client address is used for the anonymous per-IP limit.

Allowlists are stored in Postgres in full mode and in the SQLite file in lite mode when `AETHER_LITE_DATA_DIR` is set (in memory otherwise). In the [admin console](/docs/getting-started/#the-admin-console), the **Protection** button on a key edits its allowlist and spend anomaly settings.

## Spend anomaly alerts

A budget catches runaway spend only when it is used up. Spend anomaly detection notices a spike as it happens: watch a key, and when its spend over the last few minutes jumps well above its normal rate the gateway fires an alert, and can pause the key.

```bash
curl -X PUT "$GATEWAY/admin/api-keys/$KEY_ID/spend-anomaly" -H "X-Aether-Admin-Key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"anomaly_action": "block", "multiplier": 5, "min_spend_usd": 2.00}'
# or: aether keys anomaly <id> --action block --multiplier 5 --min-spend-usd 2.00
```

| Field | Default | Meaning |
|---|---|---|
| `anomaly_action` | *(required)* | `alert` sends a notification only; `block` also pauses the key |
| `multiplier` | `5` | How many times the baseline the window spend must exceed; must be greater than 1 |
| `min_spend_usd` | `1.00` | Floor: window spend below this never alerts, so a quiet key's first few requests do not page anyone |

**Detection.** Every priced request's cost (chat, Messages, Responses, embeddings and batch results, from every provider alike) is added to the key's spend history. A watched key is anomalous when its spend over the detection window (`aether.spend-anomaly.window`, default 5 minutes) is at least `min_spend_usd` **and** more than `multiplier` times its baseline: the spend over the preceding baseline period (`aether.spend-anomaly.baseline`, default 24 hours, read in whole five-minute buckets ending before the window) scaled to one window. A key with no history has a baseline of zero, so the floor alone decides. Each key alerts at most once per window. In full mode the spend history is kept in Redis (ten-second buckets for the window and five-minute buckets for the baseline, expiring when no longer needed), so every replica shares one baseline and it survives restarts; in lite mode it is kept in memory and starts empty after a restart. Settings and pause state are stored in Postgres, or in SQLite in lite mode with `AETHER_LITE_DATA_DIR` set, so a pause applies on every replica.

**Alert.** The alert goes to the same webhooks as [budget alerts](observability.md#budget-forecasts-and-alerts) (`aether.budget-alerts.webhook-urls` and `slack-webhook-urls`, with the same retries), and is counted in `aether_gateway_spend_anomalies_total{action}`. The generic JSON payload:

```json
{"event": "aether.spend.anomaly", "key_id": "6a2f...", "anomaly_action": "block",
 "window_spend_usd": 12.50, "baseline_spend_usd": 0.40, "multiplier": 5,
 "window_seconds": 300, "detected_at": "2026-12-01T10:00:00Z"}
```

**Block.** In `block` mode the request that tipped the key over still completes, and every later request with that key is refused with `429` and `title` `key_paused_anomaly` before quota or any provider call, on every endpoint that takes an API key. Refusals are counted in `aether_gateway_key_refusals_total{reason="key_paused_anomaly"}` and request-logged with status `KEY_PAUSED_ANOMALY`. The key stays paused until an operator unpauses it (`POST /admin/api-keys/{id}/spend-anomaly/unpause`, `aether keys anomaly <id> --unpause`, or the console); spend from before the unpause is not counted again.

`GET /admin/api-keys/{id}/spend-anomaly` returns the settings plus `paused`, `paused_at`, `resumed_at`, `alert_count` and `last_alert_at`; `DELETE` stops watching the key. A key with no settings is not watched.

## Stored provider credentials

Provider API keys can live in the gateway's database instead of environment variables, so adding or rotating one needs no redeploy. Set `AETHER_CREDENTIALS_MASTER_KEY` (see [configuration](/docs/configuration/#provider-credentials)), store a key, and reference it from `routing.yaml` with `credentialsRef` in place of `apiKeyEnvVar`:

```bash
curl -X POST localhost:8080/admin/provider-credentials -H "X-Aether-Admin-Key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' -d '{"name": "team-a-openai", "secret": "sk-..."}'
```

```yaml
providers:
  openai-team-a:
    type: openai
    credentialsRef: team-a-openai
```

- **Encryption**: AES-256-GCM with a random 96-bit nonce per write. The row stores the master key id, nonce and ciphertext only, and the credential name is bound in as associated data, so a ciphertext copied onto another row does not decrypt. Postgres (full mode) and SQLite (lite mode with `AETHER_LITE_DATA_DIR`) hold no plaintext; lite mode without a data directory keeps the ciphertext in memory.
- **Rotation**: `PUT /admin/provider-credentials/{name}` takes effect on the next request with no restart. The key is decrypted in memory when the upstream call is built and is never logged or returned. Decrypted keys are cached in memory for `AETHER_CREDENTIALS_CACHE_TTL` (30 s by default) so the database is not read on every call; a rotate or delete drops the entry at once on the instance that served it, and other replicas pick the change up within the TTL.
- **Providers**: every provider that authenticates with one API key can use `credentialsRef`: `openai`, `openai-compatible`, the OpenAI-compatible presets, `anthropic`, `gemini` and `ollama`. `bedrock`, `bedrock-converse` and `vertex` use [cloud credentials](#cloud-credentials-for-bedrock-and-vertex) and refuse `credentialsRef` at load, as does a provider that sets both `credentialsRef` and `apiKeyEnvVar`. A call through a provider whose referenced credential does not exist fails over like any other provider error.
- **Master-key rotation**: set the new key as `AETHER_CREDENTIALS_MASTER_KEY` with a new `AETHER_CREDENTIALS_MASTER_KEY_ID`, list the old one in `AETHER_CREDENTIALS_RETIRED_MASTER_KEYS` as `id:base64`, restart, then call `POST /admin/provider-credentials/re-encrypt`. Once it reports the rows moved, drop the retired key.
- **Master-key source**: `AETHER_CREDENTIALS_MASTER_KEY_SOURCE` picks where the current master key comes from. `env` (default) reads `AETHER_CREDENTIALS_MASTER_KEY`; `file` reads `AETHER_CREDENTIALS_MASTER_KEY_FILE`, for a mounted Kubernetes/Docker secret or a file a Vault agent renders; `aws-kms` keeps only a KMS-wrapped key in config (`AETHER_CREDENTIALS_KMS_WRAPPED_MASTER_KEY`, `AETHER_CREDENTIALS_KMS_REGION`) and unwraps it with one signed `kms:Decrypt` call at startup, using the standard AWS credential chain. Retired keys are always given as `id:base64` in `AETHER_CREDENTIALS_RETIRED_MASTER_KEYS`. Other KMSs plug in behind the same `MasterKeySource` port.

```bash
# aws-kms: wrap a fresh master key once, keep only the CiphertextBlob
aws kms generate-data-key --key-id alias/aether --key-spec AES_256 \
  --query CiphertextBlob --output text   # -> AETHER_CREDENTIALS_KMS_WRAPPED_MASTER_KEY
```

### Bring your own provider key

An API key can call a provider with its own stored credential instead of the provider's. Store the team's key, then map the gateway API key to it per provider:

```bash
curl -X PUT localhost:8080/admin/api-keys/$KEY_ID/provider-credentials -H "X-Aether-Admin-Key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' -d '{"providers": {"openai-main": "team-a-openai"}}'
```

- Requests authenticated with that key go to `openai-main` with `team-a-openai`; every other provider in the route's chain, and every other key, keep the provider's own credential. Anonymous requests never use a mapping.
- It applies to chat completions (`/v1/chat/completions`, `/v1/responses` and `/v1/messages`, streaming or not), embeddings, Anthropic `count_tokens` and batches (`/v1/files`, `/v1/batches` and result downloads) the key makes. A batch whose mapped credential is missing is refused with 400 rather than submitted on the provider's own key.
- Every provider that authenticates with one API key honours a mapping: `openai`, `openai-compatible`, the OpenAI-compatible presets, `anthropic`, `gemini` and `ollama`. `bedrock`, `bedrock-converse` and `vertex` use cloud credentials and ignore mappings.
- A mapping to a credential that was later deleted fails that provider's attempt (it fails over like any provider error) rather than quietly falling back to the gateway's own key.
- Mapping changes apply at once on the instance that took them and within `AETHER_CREDENTIALS_CACHE_TTL` elsewhere.

### Secrets in logs

The gateway's log configuration (`logback-spring.xml`) passes every log message and stack trace through a scrubber that replaces common key shapes with `[REDACTED]`: `sk-…` (OpenAI, Anthropic, OpenRouter), `AIza…` and `ya29.…` (Google), `AKIA…`/`ASIA…` (AWS access key ids), `gsk_…` (Groq), `xai-…`, this gateway's own `aeth_…` keys, `Bearer …` tokens and `api_key=`/`x-api-key:` values. It is a safety net: nothing in the gateway logs a key on purpose. It covers the default console log pattern; if you replace the logging configuration with your own (for example structured JSON logs), keep the `ScrubbedMessageConverter`/`ScrubbedThrowableConverter` conversion rules.

See ADR-020 and ADR-023 for the design.

## PII redaction

Each API key can strip personal data and secrets from requests before they reach any provider ([ADR-012](../adr/012-reversible-pii-redaction.md)). Detected categories: `EMAIL`, `PHONE`, `CREDIT_CARD` (Luhn-checked), `IBAN` (mod-97-checked), `SSN`, `IP_ADDRESS` (IPv4 and IPv6) and `SECRET` (AWS access keys, GitHub tokens, OpenAI- and Anthropic-style keys, private key blocks, JWTs).

```bash
curl -X PUT localhost:8080/admin/api-keys/$KEY_ID/pii-policy \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY" -H 'Content-Type: application/json' \
  -d '{"mode": "redact", "categories": ["EMAIL", "SECRET"]}'
```

| Mode | What the provider sees | What the client gets |
|---|---|---|
| `off` (default) | The request as sent | The provider's reply |
| `redact` | `[EMAIL_1]`, `[SECRET_1]`, ... | The reply with every placeholder swapped back for the original, streaming included |
| `mask` | Placeholders | The reply with placeholders left in place |
| `block` | Nothing | `400 pii_detected`, naming the categories found, never the values |

Omit `categories` to act on every category. Each distinct value gets one placeholder per request, reused across messages. The mapping exists only in memory for the life of the request. Chat messages of every role (tool-call arguments included) and embeddings inputs are scanned. Images and documents are not scanned: they reach the provider as sent. Cached responses are stored in placeholder form, so a cache hit never returns another caller's values ([cache correctness](../design/cache-correctness.md#pii-redaction-and-the-cache)). `aether_gateway_pii_detections_total{category,action}` counts detections; values are never logged or exported.

## Tool-result screening (prompt injection)

Agents feed tool output (web pages, files, API responses) back to the model, and injected instructions in that content are a major risk. On `POST /v1/chat/completions` (and `/v1/messages` and `/v1/responses`, which are translated into the same pipeline, so Anthropic `tool_result` blocks and Responses `function_call_output` items are covered), the gateway can screen every `role: "tool"` message of a keyed request before it reaches any provider. Other roles are not screened; anonymous requests are not screened.

| Mode | Effect when a tool result looks like an injection |
|---|---|
| `off` (default) | Nothing is checked |
| `flag` | The request goes on unchanged; the response carries `X-Aether-Tool-Result-Flagged: <rules>` (comma-separated, e.g. `hidden_unicode,ignore_instructions`) |
| `strip` | The request goes on with each suspicious tool result neutralised: hidden Unicode is removed, chat-template tokens are replaced with `[removed control token]`, and the text is wrapped in `<untrusted_tool_output>` tags behind a note telling the model to treat it as data. The response carries `X-Aether-Tool-Result-Stripped: <rules>`. Clean tool results are forwarded untouched |
| `block` | `400 tool_result_rejected`, naming the rules that fired, never the content. No provider is called, the quota reservation is released, and the request log records status `TOOL_RESULT_BLOCKED` |

```yaml
aether:
  tool-screening:
    default-mode: flag          # every key (AETHER_TOOL_SCREENING_DEFAULT_MODE)
    keys:
      6a2f4c1e-...-000000000031: block   # one key's override
```

The default detector is rule-based. Rules: `ignore_instructions` (an imperative such as "ignore/disregard all previous instructions"), `role_override` ("you are now ..."), `new_instructions` ("new instructions:"), `reveal_system_prompt` ("reveal the system prompt"), `chat_template_token` (`<|im_start|>`, `[INST]`, `<<SYS>>` and similar) and `hidden_unicode` (zero-width spaces, bidirectional overrides, Unicode tag characters; the zero-width joiner used by emoji is allowed). Phrases must read as an instruction to the model, so code identifiers and documentation that merely mention "instructions" or "system prompt" pass. `aether_gateway_tool_result_injection_total{rule,action}` counts detections.

**Optional classifier.** Set `aether.tool-screening.classifier.model` to a route alias and tool results the rules find clean are also judged by that model, served by whichever provider the route points at (OpenAI-compatible, Anthropic, Gemini, Vertex, Bedrock, Bedrock Converse or Ollama) through the normal routing chain. The classifier call belongs to the caller: it is reserved against and reconciled to their key's quota, admitted against and charged to their customer budget, counted in the key's spend-anomaly window and the cost metrics, and written to the request log as its own row under their key and attribution, with the classifier route as `route_alias`. If the quota or the customer budget rejects it, the classifier is not called and the fail mode applies. A positive verdict is reported as rule `classifier`. Each call has a latency budget (`aether.tool-screening.classifier.timeout`, default `2s`). When the call overruns the budget or fails, `fail-mode: open` (the default) lets the text pass, and `fail-mode: closed` reports rule `classifier_unavailable`, so the key's mode (flag, strip or block) applies. `aether_gateway_tool_result_classifier_total{outcome}` counts each consultation as `injection`, `clean`, `fail_open` or `fail_closed`.

```yaml
aether:
  tool-screening:
    default-mode: block
    classifier:
      model: injection-judge    # a route alias from routing.yml
      timeout: 1500ms
      fail-mode: open           # or closed
```

**Logging.** The request log, and so the [session timeline](agents.md#agent-sessions-and-runaway-guards), records the rule names that fired as `toolResultFlags` for flagged, stripped and blocked requests. The tool output itself is never logged.

Where it runs: after prompt resolution, tier routing, [payload limits](cost.md#payload-limits-for-long-agent-conversations) (so a trimmed tool result is screened in its trimmed form), the attachment size cap and the quota reservation, and before [PII redaction](#pii-redaction), so the detector sees the text the client sent rather than PII placeholders. A blocked request never reaches the cache or a provider.

The per-key mode comes from configuration (`aether.tool-screening.keys`); it is not yet editable through the admin API.

## Canary tokens (system prompt leakage)

A leaked system prompt is a common injection outcome (OWASP LLM07). A route can set `canary:` so the gateway notices when a response reveals the system prompt:

```yaml
routes:
  - alias: support-bot
    chain:
      - { provider: openai, model: gpt-4o-mini }
    canary: block        # off (default), flag or block; a bare `on` means flag
```

With `canary: flag` or `block`, every request the gateway sends to a provider on that route carries a fresh random marker, an HTML comment such as `<!-- aether-canary-3f9c... -->`, at the end of the system prompt, so the original system text stays an unchanged prefix. A system message carrying a `cache_control` breakpoint is left byte-identical and the marker goes in its own system message right after it; a request with no system prompt gets a system message holding only the marker. The marker lives only in memory for that request. It is added after the cache key is computed and only to the copy of the request sent to the provider, so it is never part of a cache key, and it is stripped from a response before that response is cached. With `canary: off` (or no `canary:` key) the system prompt is forwarded unchanged.

Provider prompt caching (Anthropic `cache_control`, OpenAI automatic prefix caching, Gemini context caching) still hits on the system prompt. But the marker differs on every call, so everything after it, mainly the conversation messages, can no longer be reused from the provider's cache. Expect fewer provider prompt-cache hits on the message portion of requests on a route with canaries on.

The response text is scanned for the marker's random token, so a leak is caught even when the model drops the comment syntax. Streams are scanned incrementally with a small carry-over window, so a token split across chunks is still found.

| Mode | Non-streamed response that reveals the marker | Streamed response that reveals the marker |
|---|---|---|
| `flag` | Returned with the token stripped; `X-Aether-Canary-Leak: true` | Streamed on (headers are already sent, so there is no header) |
| `block` | Replaced by `502 canary_leak`, with `X-Aether-Canary-Leak: true`; nothing is cached | The chunk that completes the token is not sent; the stream ends with an `error` data event (`code: canary_leak`) and no `[DONE]`; nothing is cached |

Either way the leak is counted in `aether_gateway_canary_leaks_total{route,action}` and the request log records error code `canary_leak` (status `BLOCKED` in block mode). Provider tokens spent on a blocked response are still charged and logged. It is provider-neutral: the marker is added before the request reaches any adapter, so every provider sees the same system prompt.

Not yet available: a per-key setting (canaries are per route), scanning tool-call arguments and reasoning output (only response text is scanned), and stripping the token from a flagged stream as it is sent (pieces of it reach the client; the cached copy is stripped).

## Policy rules

Organisation-wide rules live in one file, `policies.yaml` (path from `POLICIES_CONFIG_PATH`, default `policies.yaml` in the working directory; a missing file means no rules). Edit it and `POST /admin/policies/reload`; no restart is needed. A file with an unknown field, action, mode or forced parameter, a duplicate rule `id`, a `deny` rule without a `reason`, or a `force` rule without a `set` is rejected with 400 and the previous rules stay in force.

```yaml
mode: enforce            # or dry-run
providerRegions:         # provider ID (as in routing.yaml) -> region; used by region / regionNotIn
  bedrock-eu: eu
  vertex-eu: eu
  openai: us
rules:
  - id: ops-exempt       # first matching rule wins, so exemptions go first
    match:
      keyTags: [team:ops]
    action: allow
  - id: research-routes
    match:
      keyTags: [team:research]                 # key has any of these tags
      routeAliasNotIn: [research-small, research-large]
    action: deny
    reason: research keys may only use the research routes
  - id: temperature-cap
    match:
      temperatureAbove: 1.2                    # strictly above
    action: deny
    reason: temperature above 1.2 is not allowed
  - id: eu-residency
    match:
      keyTags: [data:eu]
      regionNotIn: [eu]                        # the route can reach a provider outside the EU
    action: deny
    reason: EU keys must stay on EU providers
  - id: batch-defaults
    match:
      keyTags: [team:batch]
    action: force                              # overrides the request, then evaluation continues
    set:
      max_tokens: 1024
      temperature: 0.2
```

| Condition | Matches when |
|---|---|
| `keyTags` | the API key has at least one of these tags (set with `tags` on `POST`/`PATCH /admin/api-keys`); anonymous requests have no tags |
| `routeAlias` | the `model` the client asked for is one of these |
| `routeAliasNotIn` | the `model` the client asked for is none of these |
| `temperatureAbove` | the request sets `temperature` above this value |
| `maxTokensAbove` | the request sets `max_tokens` (or `max_completion_tokens`) above this value |
| `topPAbove` | the request sets `top_p` above this value |
| `model` | the route can send the request to one of these upstream models |
| `provider` | the route can send the request to one of these providers |
| `providerNotIn` | the route can send the request to a provider outside this list |
| `region` | the route can send the request to a provider in one of these regions |
| `regionNotIn` | the route can send the request to a provider outside these regions; a provider missing from `providerRegions` counts as outside every region |

Provider, model and region conditions look at the whole chain of the route the request will use (after a [tiered](routing.md#cost-aware-tiered-routing) or [A/B](routing.md#ab-traffic-split-between-routes) route has picked its target), fallbacks included, because any of them may serve the request. So a residency rule denies a route that could fail over to a provider outside the region, before anything is sent. Every provider type is treated the same: regions are whatever you declare in `providerRegions`.

Actions: `allow` and `deny` end evaluation (the first one that matches decides). `force` sets `temperature`, `max_tokens` and/or `top_p` (in `set`) and evaluation carries on, so a later `deny` can still refuse the request; when two force rules set the same parameter the earlier one wins. Conditions are always checked against the request as the client sent it. A forced request carries `X-Aether-Policy-Forced: <id>[,<id>...]`.

Every condition a rule sets must hold; a rule with an empty `match` matches every request. A request no rule matches is allowed. A denied request gets `403 policy_denied` with the rule ID and reason in `detail` and an `X-Aether-Policy-Rule: <id>` header, and the gateway logs the rule ID, key ID and route. With `mode: dry-run` no rule is enforced: the request goes ahead, the response carries `X-Aether-Policy-Dry-Run: <id>` naming the rule that would have denied it, and the match is logged; force rules change nothing in dry-run. Every match is counted in `aether_gateway_policy_matches_total{rule,outcome}` (`outcome` is `deny`, `would_deny` or `force`).

`GET /admin/policies` shows the mode, provider regions and rules in force, so you can confirm what a reload picked up. Check a rule before relying on it:

```bash
curl "localhost:8080/admin/policies/test?keyTags=team:research&routeAlias=frontier&temperature=0.7" \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY"
# {"decision":"deny","ruleId":"research-routes","reason":"research keys may only use the research routes"}
curl "localhost:8080/admin/policies/test?keyTags=data:eu&routeAlias=chat&providers=bedrock-eu,openai&models=claude&maxTokens=4000&topP=0.9" \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY"
# {"decision":"deny","ruleId":"eu-residency","reason":"EU keys must stay on EU providers"}
```

The test endpoint does not look up routes: pass the providers and models of the route you want to check in `providers` and `models`. An allowed request that force rules changed reports `forced` and `forcedBy`.

Where it runs: on `POST /v1/chat/completions` (and `/v1/messages` and `/v1/responses`, which share that pipeline), right after the API key is resolved and before payload limits, the quota reservation, tool-result screening, PII redaction, the cache and routing. A denied request reserves no quota and reaches no provider. Rules see the alias the client asked for, before a [tiered route](routing.md#cost-aware-tiered-routing) picks a tier. Policies decide whether a request may run; the per-key controls (PII redaction, payload limits, tool-result screening, reasoning budget, session caps) still apply to every request a policy allows. On `POST /v1/embeddings` the same rules run once the key is admitted (parameter conditions never match there and force rules have nothing to set); a denied embeddings request releases its quota reservation, is refused with `403 policy_denied` and is recorded in the request log with status `POLICY_DENIED`. See [ADR-016](../adr/016-policy-rules-as-configuration.md).

## Cloud credentials for Bedrock and Vertex

By default `bedrock`, `bedrock-converse` and `vertex` providers read static credentials from the environment variables named in `routing.yaml` (see [routing policy](/docs/design/routing-policy)). Set `credentials: default` on a provider to use the cloud's default credential chain instead, as most production deployments do:

```yaml
providers:
  bedrock-us-east:
    type: bedrock
    region: us-east-1
    credentials: default
  vertex-us-east5:
    type: vertex
    region: us-east5
    project: your-gcp-project
    credentials: default
```

**AWS** sources are tried in this order; the first that yields credentials is used:

| Source | Read from |
|---|---|
| Environment | `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_SESSION_TOKEN` |
| Shared profile | `AWS_PROFILE` (default `default`) in `AWS_SHARED_CREDENTIALS_FILE` (default `~/.aws/credentials`), then `AWS_CONFIG_FILE` (default `~/.aws/config`); static keys only |
| Web identity (EKS IRSA) | `AWS_WEB_IDENTITY_TOKEN_FILE` + `AWS_ROLE_ARN` (+ optional `AWS_ROLE_SESSION_NAME`), exchanged with STS `AssumeRoleWithWebIdentity` at the regional endpoint for `AWS_REGION` |
| Container (ECS task role, EKS Pod Identity) | `AWS_CONTAINER_CREDENTIALS_RELATIVE_URI` (against `169.254.170.2`) or `AWS_CONTAINER_CREDENTIALS_FULL_URI` (https, loopback or the ECS/EKS credential address only), with `AWS_CONTAINER_AUTHORIZATION_TOKEN_FILE` or `AWS_CONTAINER_AUTHORIZATION_TOKEN` |
| EC2 instance role | IMDSv2 at `169.254.169.254`, 1-second timeouts; skipped when `AWS_EC2_METADATA_DISABLED=true` |

**Google** sources are tried in this order:

| Source | Read from |
|---|---|
| `GOOGLE_APPLICATION_CREDENTIALS` | A file holding a service-account key, gcloud user credentials (`authorized_user`), or an `external_account` (workload identity federation) with a `file` or `url` subject token, optionally impersonating a service account |
| gcloud ADC file | `$CLOUDSDK_CONFIG/application_default_credentials.json` (default `~/.config/gcloud/`) |
| Metadata server (GCE, GKE Workload Identity, Cloud Run) | `http://metadata.google.internal` (or `GCE_METADATA_HOST`), 1-second timeouts |

Every Google token URL read from a credentials file must use `https` and a trusted host: `oauth2.googleapis.com`, `sts.googleapis.com`, `iamcredentials.googleapis.com`, or one listed in `AETHER_VERTEX_TOKEN_HOSTS`.

Credentials are fetched on the first request, not at startup. Temporary credentials and access tokens are cached, refreshed in the background from 5 minutes before they expire, and refreshed in-line if less than 1 minute remains. If no source yields credentials, calls fail with `401 provider_credentials_missing` and the chain is retried a few minutes later; if a source fails (STS down, unreadable token file), calls fail with a retryable `502 provider_auth_unavailable` so the router fails over. The metadata addresses are called only to fetch credentials: a provider `baseUrl` pointing at them is still rejected by the SSRF check.

Not supported yet: AWS SSO and `role_arn`/`source_profile`/`credential_process` profiles, and Google external accounts sourced from AWS or an executable.
