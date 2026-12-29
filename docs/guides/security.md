---
title: Security
description: "Authentication, IP allowlists, spend anomaly alerts, stored and cloud provider credentials, PII redaction, tool-result screening, canary tokens and policy rules."
sidebar:
  order: 6
---

How to lock down who can call the gateway, what a key may spend and reach, and what data leaves for a provider. Every control here works the same for every provider.

## Authentication

[Stable](feature-status.md#stable)

Send `Authorization: Bearer <api-key>`. The key's rate limit, concurrency cap and monthly token budget apply, and usage is attributed to it. Keys are created through the [admin API](admin-api.md) and stored as salted hashes.

A request with no key, or an unrecognised one, gets **`401 unauthenticated` by default** (the two cases look identical, so keys can't be probed). Otherwise it would be served unmetered on your provider credentials.

`AETHER_SECURITY_ALLOW_ANONYMOUS=true` serves anonymous requests unmetered, rate-limited per source IP. Docker Compose turns it on; the Kubernetes manifests leave it off.

## Per-key IP allowlists

[Beta](feature-status.md#beta) · Since 1.5.0.

Limit a key to the networks it was issued for, so a leaked key is useless elsewhere:

```bash
curl -X PUT "$GATEWAY/admin/api-keys/$KEY_ID/ip-allowlist" -H "X-Aether-Admin-Key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' -d '{"allowed_ips": ["10.0.0.0/8", "2001:db8::/32", "203.0.113.9"]}'
# or: aether keys allowlist <id> --ip 10.0.0.0/8 --ip 203.0.113.9   (--clear removes it)
```

- Entries are IPv4/IPv6 addresses or CIDR blocks; host names get `400`. An empty list removes the restriction.
- Other addresses get `403 ip_not_allowed` (on the MCP gateway, JSON-RPC error `-32003`), before policies, quota or any provider call, on every endpoint that takes an API key (`/v1/*`, batches, files, `count_tokens`, `/mcp/{server}`).
- Refusals are counted in `aether_gateway_key_refusals_total{reason="ip_not_allowed"}` and request-logged with status `IP_NOT_ALLOWED`.

**Behind a proxy.** By default the connection's own address is used and `X-Forwarded-For`/`Forwarded` are ignored. List your proxies in `aether.security.trusted-proxies` (`AETHER_SECURITY_TRUSTED_PROXIES`, comma-separated addresses or CIDRs); then the client is the rightmost hop that isn't a trusted proxy. RFC 7239 `Forwarded` wins over `X-Forwarded-For` when both are sent. The same address drives the anonymous per-IP limit.

Allowlists persist in Postgres (full mode) or SQLite (lite mode with `AETHER_LITE_DATA_DIR`), else in memory. The console's **Protection** button on a key edits allowlists and spend anomaly settings.

## Spend anomaly alerts

[Beta](feature-status.md#beta) · Completed in 1.6.0.

A budget only stops spend once it's used up. Anomaly detection fires when a key's recent spend jumps well above its normal rate, and can pause the key.

```bash
curl -X PUT "$GATEWAY/admin/api-keys/$KEY_ID/spend-anomaly" -H "X-Aether-Admin-Key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' -d '{"anomaly_action": "block", "multiplier": 5, "min_spend_usd": 2.00}'
# or: aether keys anomaly <id> --action block --multiplier 5 --min-spend-usd 2.00
```

| Field | Default | Meaning |
|---|---|---|
| `anomaly_action` | *(required)* | `alert` notifies only; `block` also pauses the key |
| `multiplier` | `5` | Window spend must exceed this many times the baseline; must be > 1 |
| `min_spend_usd` | `1.00` | Window spend below this never alerts |

**Detection.** A key is anomalous when its spend in the window (`aether.spend-anomaly.window`, default 5 min) is at least `min_spend_usd` and more than `multiplier` × its baseline (spend over `aether.spend-anomaly.baseline`, default 24 h, scaled to one window). Every priced request counts (chat, Messages, Responses, embeddings, batch results). No history means a zero baseline, so the floor decides. At most one alert per key per window. Spend history is shared via Redis in full mode; in lite mode it is in memory and resets on restart.

**Alert.** Sent to the [budget alert](observability.md#budget-forecasts-and-alerts) webhooks (`aether.budget-alerts.webhook-urls`, `slack-webhook-urls`) and counted in `aether_gateway_spend_anomalies_total{action}`:

```json
{"event": "aether.spend.anomaly", "key_id": "6a2f...", "anomaly_action": "block",
 "window_spend_usd": 12.50, "baseline_spend_usd": 0.40, "multiplier": 5,
 "window_seconds": 300, "detected_at": "2026-12-01T10:00:00Z"}
```

**Block.** The request that tipped it over completes; later requests get `429 key_paused_anomaly` on every keyed endpoint (counted in `aether_gateway_key_refusals_total{reason="key_paused_anomaly"}`, logged as `KEY_PAUSED_ANOMALY`). The pause applies on every replica until an operator unpauses (`POST /admin/api-keys/{id}/spend-anomaly/unpause`, `aether keys anomaly <id> --unpause`, or the console).

`GET /admin/api-keys/{id}/spend-anomaly` returns settings plus `paused`, `paused_at`, `resumed_at`, `alert_count`, `last_alert_at`; `DELETE` stops watching.

## Stored provider credentials

[Beta](feature-status.md#beta) · Completed in 1.6.0; the AWS KMS master-key source is tested against a stub only.

Keep provider API keys in the gateway's database so adding or rotating one needs no redeploy. Set `AETHER_CREDENTIALS_MASTER_KEY` (see [configuration](/docs/configuration/#provider-credentials)), store a key, and reference it with `credentialsRef` instead of `apiKeyEnvVar`:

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

- **Encryption:** AES-256-GCM, credential name bound as associated data; the database holds no plaintext. Keys are never logged or returned.
- **Rotation:** `PUT /admin/provider-credentials/{name}` applies on the next request. Decrypted keys are cached for `AETHER_CREDENTIALS_CACHE_TTL` (default 30 s), so other replicas pick changes up within that.
- **Providers:** `openai`, `openai-compatible` and presets, `anthropic`, `gemini`, `ollama`. `bedrock`, `bedrock-converse` and `vertex` use [cloud credentials](#cloud-credentials-for-bedrock-and-vertex) and refuse `credentialsRef` at load, as does setting both `credentialsRef` and `apiKeyEnvVar`. A missing referenced credential fails over like any provider error.
- **Master-key rotation:** set the new key with a new `AETHER_CREDENTIALS_MASTER_KEY_ID`, list the old one in `AETHER_CREDENTIALS_RETIRED_MASTER_KEYS` as `id:base64`, restart, call `POST /admin/provider-credentials/re-encrypt`, then drop the retired key.
- **Master-key source** (`AETHER_CREDENTIALS_MASTER_KEY_SOURCE`): `env` (default); `file` reads `AETHER_CREDENTIALS_MASTER_KEY_FILE` (a mounted secret); `aws-kms` unwraps `AETHER_CREDENTIALS_KMS_WRAPPED_MASTER_KEY` with one `kms:Decrypt` in `AETHER_CREDENTIALS_KMS_REGION` at startup, using the standard AWS credential chain.

```bash
# aws-kms: wrap a fresh master key once, keep only the CiphertextBlob
aws kms generate-data-key --key-id alias/aether --key-spec AES_256 \
  --query CiphertextBlob --output text   # -> AETHER_CREDENTIALS_KMS_WRAPPED_MASTER_KEY
```

### Bring your own provider key

Make one gateway API key call a provider with its own stored credential:

```bash
curl -X PUT localhost:8080/admin/api-keys/$KEY_ID/provider-credentials -H "X-Aether-Admin-Key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' -d '{"providers": {"openai-main": "team-a-openai"}}'
```

- Only that key, only that provider; other chain members and keys keep the provider's own credential. Anonymous requests never use a mapping.
- Covers chat (`/v1/chat/completions`, `/v1/responses`, `/v1/messages`), embeddings, `count_tokens` and batches. A batch whose mapped credential is missing is refused with `400`.
- Same provider types as `credentialsRef`; cloud providers ignore mappings.
- A mapping to a deleted credential fails that attempt (and fails over) rather than falling back to the gateway's key.
- A mapped key that the provider refuses (`401`, `403`) ends the request with `provider_auth_failed`; it is [not retried with another key](routing.md#when-a-provider-refuses-the-gateways-key).
- Changes apply within `AETHER_CREDENTIALS_CACHE_TTL` on other replicas.

### Secrets in logs

Log messages and stack traces pass through a scrubber that replaces common key shapes with `[REDACTED]`: `sk-…`, `AIza…`, `ya29.…`, `AKIA…`/`ASIA…`, `gsk_…`, `xai-…`, `aeth_…`, `Bearer …`, `api_key=`/`x-api-key:`. It's a safety net for the default console pattern; if you replace `logback-spring.xml` (e.g. JSON logs), keep the `ScrubbedMessageConverter`/`ScrubbedThrowableConverter` rules. The one exception is deliberate and narrow: in lite mode, a run with no `AETHER_ADMIN_API_KEY` prints the key it generated on a single `AETHER ADMIN KEY: ...` line straight to stdout, outside the logging pipeline, because the operator cannot use the admin API otherwise. Nothing else bypasses the scrubber.

## PII redaction

[Stable](feature-status.md#stable) · Pattern-based: it finds the categories listed here, nothing else.

Strip personal data and secrets from a key's requests before they reach any provider ([ADR-012](../adr/012-reversible-pii-redaction.md)). Categories: `EMAIL`, `PHONE`, `CREDIT_CARD` (Luhn), `IBAN` (mod-97), `SSN`, `IP_ADDRESS`, `SECRET` (AWS keys, GitHub tokens, OpenAI/Anthropic keys, private key blocks, JWTs).

```bash
curl -X PUT localhost:8080/admin/api-keys/$KEY_ID/pii-policy \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY" -H 'Content-Type: application/json' \
  -d '{"mode": "redact", "categories": ["EMAIL", "SECRET"]}'
```

| Mode | Provider sees | Client gets |
|---|---|---|
| `off` (default) | The request as sent | The provider's reply |
| `redact` | `[EMAIL_1]`, `[SECRET_1]`, ... | Reply with placeholders swapped back, streaming included |
| `mask` | Placeholders | Reply with placeholders left in |
| `block` | Nothing | `400 pii_detected`, naming categories, never values |

- Omit `categories` for all. Each distinct value gets one placeholder per request; the mapping lives only in memory.
- Scans chat messages of every role (tool-call arguments included) and embeddings inputs. Images and documents are **not** scanned.
- The cache stores placeholder form, so a hit never returns another caller's values ([cache correctness](../design/cache-correctness.md#pii-redaction-and-the-cache)).
- `aether_gateway_pii_detections_total{category,action}` counts detections; values are never logged.

## Tool-result screening (prompt injection)

[Beta](feature-status.md#beta) · Completed in 1.6.0.

Screens `role: "tool"` messages (also Anthropic `tool_result` and Responses `function_call_output`) of keyed requests for injected instructions before any provider sees them. Other roles and anonymous requests are not screened.

| Mode | When a tool result looks like an injection |
|---|---|
| `off` (default) | Nothing is checked |
| `flag` | Request unchanged; response carries `X-Aether-Tool-Result-Flagged: <rules>` |
| `strip` | Suspicious results neutralised (hidden Unicode removed, template tokens replaced with `[removed control token]`, text wrapped in `<untrusted_tool_output>` with a treat-as-data note); `X-Aether-Tool-Result-Stripped: <rules>` |
| `block` | `400 tool_result_rejected` naming the rules; no provider call, quota released, logged as `TOOL_RESULT_BLOCKED` |

```yaml
aether:
  tool-screening:
    default-mode: flag          # every key (AETHER_TOOL_SCREENING_DEFAULT_MODE)
    keys:
      6a2f4c1e-...-000000000031: block   # per-key override (config only, not yet in the admin API)
```

Rules: `ignore_instructions`, `role_override` ("you are now ..."), `new_instructions`, `reveal_system_prompt`, `chat_template_token` (`<|im_start|>`, `[INST]`, `<<SYS>>`...) and `hidden_unicode` (zero-width, bidi overrides, tag characters; emoji ZWJ allowed). Phrases must read as an instruction, so code that merely mentions "instructions" passes. Counted in `aether_gateway_tool_result_injection_total{rule,action}`.

**Optional classifier.** Set `aether.tool-screening.classifier.model` to a route alias and results the rules pass are also judged by that model (any provider, normal routing). The call is billed to the caller: their quota, customer budget, spend-anomaly window and request log (its own row). If quota or budget rejects it, the fail mode applies. A positive verdict reports rule `classifier`. On timeout (`aether.tool-screening.classifier.timeout`, default `2s`) or error, `fail-mode: open` (default) passes the text; `closed` reports `classifier_unavailable` so the key's mode applies. Counted in `aether_gateway_tool_result_classifier_total{outcome}` (`injection`, `clean`, `fail_open`, `fail_closed`).

```yaml
aether:
  tool-screening:
    default-mode: block
    classifier:
      model: injection-judge
      timeout: 1500ms
      fail-mode: open           # or closed
```

Screening runs after [payload limits](cost.md#payload-limits-for-long-agent-conversations) (trimmed results are screened as trimmed) and quota reservation, and before [PII redaction](#pii-redaction). Fired rule names are logged as `toolResultFlags` (visible in the [session timeline](agents.md#agent-sessions-and-runaway-guards)); tool output itself is never logged.

## Canary tokens (system prompt leakage)

[Beta](feature-status.md#beta) · Unit-tested only.

Detect a response that reveals the system prompt (OWASP LLM07):

```yaml
routes:
  - alias: support-bot
    chain:
      - { provider: openai, model: gpt-4o-mini }
    canary: block        # off (default), flag or block; a bare `on` means flag
```

Each provider call on the route gets a fresh random marker (`<!-- aether-canary-3f9c... -->`) appended to the system prompt (in its own system message after any `cache_control` block; added if there is no system prompt). It is never part of a cache key and is stripped before caching. The response is scanned for the token, across stream chunks too.

| Mode | Non-streamed leak | Streamed leak |
|---|---|---|
| `flag` | Returned with token stripped; `X-Aether-Canary-Leak: true` | Streamed on (no header possible) |
| `block` | `502 canary_leak`, `X-Aether-Canary-Leak: true`; not cached | Stream ends with an `error` event (`code: canary_leak`), no `[DONE]`; not cached |

Leaks are counted in `aether_gateway_canary_leaks_total{route,action}` and logged with error code `canary_leak`. Provider tokens spent on a blocked response are still charged.

**Trade-off:** provider prompt caching still hits on the system prompt, but the marker changes every call, so messages after it lose provider cache hits.

Not yet: per-key canaries, scanning tool-call arguments or reasoning, stripping the token from a flagged stream.

## Policy rules

[Beta](feature-status.md#beta) · Completed in 1.6.0.

Organisation-wide allow/deny/force rules live in `policies.yaml` (path `POLICIES_CONFIG_PATH`; missing file means no rules). Edit, then `POST /admin/policies/reload`. An invalid file (unknown field, duplicate `id`, `deny` without `reason`, `force` without `set`) gets `400` and the old rules stay.

```yaml
mode: enforce            # or dry-run
providerRegions:         # provider ID -> region, for region / regionNotIn
  bedrock-eu: eu
  vertex-eu: eu
  openai: us
rules:
  - id: ops-exempt       # first matching allow/deny wins, so exemptions go first
    match: { keyTags: [team:ops] }
    action: allow
  - id: research-routes
    match:
      keyTags: [team:research]
      routeAliasNotIn: [research-small, research-large]
    action: deny
    reason: research keys may only use the research routes
  - id: eu-residency
    match:
      keyTags: [data:eu]
      regionNotIn: [eu]
    action: deny
    reason: EU keys must stay on EU providers
  - id: batch-defaults
    match: { keyTags: [team:batch] }
    action: force        # overrides the request, then evaluation continues
    set: { max_tokens: 1024, temperature: 0.2 }
```

| Condition | Matches when |
|---|---|
| `keyTags` | the key has any of these tags (`tags` on `POST`/`PATCH /admin/api-keys`); anonymous has none |
| `routeAlias` / `routeAliasNotIn` | the requested `model` is / is not one of these |
| `temperatureAbove`, `maxTokensAbove`, `topPAbove` | the request sets that value strictly above this |
| `model`, `provider` | the route can send to one of these models / providers |
| `providerNotIn` | the route can send to a provider outside this list |
| `region` / `regionNotIn` | the route can send to a provider in / outside these regions (unlisted providers count as outside every region) |

- All conditions in a rule must hold; empty `match` matches everything; no match means allowed.
- Provider/model/region conditions check the **whole chain**, fallbacks included (after a [tiered](routing.md#cost-aware-tiered-routing) or [A/B](routing.md#ab-traffic-split-between-routes) route picks its target), so a route that *could* leave the region is denied. Alias conditions see the alias before a tier is picked.
- `force` sets `temperature`, `max_tokens`, `top_p`; earlier force wins on conflicts; response carries `X-Aether-Policy-Forced: <ids>`. Conditions always see the request as sent.
- Denied: `403 policy_denied` with rule ID and reason, `X-Aether-Policy-Rule: <id>`; no quota reserved, no provider reached.
- `mode: dry-run`: nothing enforced or forced; response carries `X-Aether-Policy-Dry-Run: <id>`.
- Counted in `aether_gateway_policy_matches_total{rule,outcome}` (`deny`, `would_deny`, `force`).
- Runs on chat, Messages and Responses right after key lookup. On `/v1/embeddings` too (parameter conditions never match; denied requests are logged as `POLICY_DENIED`). Per-key controls still apply to allowed requests. See [ADR-016](../adr/016-policy-rules-as-configuration.md).

`GET /admin/policies` shows what's loaded. Test a rule (pass the route's `providers` and `models` yourself; the endpoint doesn't look up routes):

```bash
curl "localhost:8080/admin/policies/test?keyTags=data:eu&routeAlias=chat&providers=bedrock-eu,openai&models=claude&maxTokens=4000&topP=0.9" \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY"
# {"decision":"deny","ruleId":"eu-residency","reason":"EU keys must stay on EU providers"}
```

## Cloud credentials for Bedrock and Vertex

[Beta](feature-status.md#beta) · Tested against stub token and metadata endpoints; never used against AWS or Google.

`bedrock`, `bedrock-converse` and `vertex` read static credentials from env vars named in `routing.yaml` by default. Set `credentials: default` to use the cloud's default chain:

```yaml
providers:
  bedrock-us-east: { type: bedrock, region: us-east-1, credentials: default }
  vertex-us-east5: { type: vertex, region: us-east5, project: your-gcp-project, credentials: default }
```

**AWS**, first source that yields credentials wins:

| Source | Read from |
|---|---|
| Environment | `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_SESSION_TOKEN` |
| Shared profile | `AWS_PROFILE` in `AWS_SHARED_CREDENTIALS_FILE`, then `AWS_CONFIG_FILE`; static keys only |
| Web identity (EKS IRSA) | `AWS_WEB_IDENTITY_TOKEN_FILE` + `AWS_ROLE_ARN` (+ `AWS_ROLE_SESSION_NAME`), via regional STS for `AWS_REGION` |
| Container (ECS, EKS Pod Identity) | `AWS_CONTAINER_CREDENTIALS_RELATIVE_URI` or `_FULL_URI`, with `AWS_CONTAINER_AUTHORIZATION_TOKEN_FILE` or `_TOKEN` |
| EC2 instance role | IMDSv2, 1 s timeouts; skipped when `AWS_EC2_METADATA_DISABLED=true` |

**Google**, in order:

| Source | Read from |
|---|---|
| `GOOGLE_APPLICATION_CREDENTIALS` | Service-account key, `authorized_user`, or `external_account` (file/url subject token, optional impersonation) |
| gcloud ADC file | `$CLOUDSDK_CONFIG/application_default_credentials.json` |
| Metadata server (GCE, GKE, Cloud Run) | `metadata.google.internal` (or `GCE_METADATA_HOST`), 1 s timeouts |

Google token URLs must be `https` on `oauth2`, `sts` or `iamcredentials.googleapis.com`, or a host in `AETHER_VERTEX_TOKEN_HOSTS`.

Credentials are fetched on first request and refreshed before expiry. No source: `401 provider_credentials_missing`, and the router moves on to the next provider without retrying ([missing credentials](providers.md#missing-credentials)). A failing source: retryable `502 provider_auth_unavailable`, so the router fails over.

Not yet: AWS SSO, `role_arn`/`source_profile`/`credential_process` profiles, and Google external accounts sourced from AWS or an executable.
