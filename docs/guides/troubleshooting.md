---
title: Troubleshooting
description: "What the gateway's error responses mean and how to fix them: 401, 403, 400 unknown_route, cache bypasses, 429 quota and budget, 413 payload limits, failover that stops early, provider auth failures and rejected reloads."
---

Errors on `/v1/*` are RFC 9457 problem details: `type` is `https://aether.dev/problems/<code>`, `title` is a short code, `detail` says what happened. Look up the `title` (or the `type`'s last segment) below. On the [Anthropic Messages API](api.md#anthropic-messages-api) the same failures come back in Anthropic's error shape. The [request log](observability.md) records each refusal with its status and error code.

## 401 `unauthenticated`

```json
{"type":"https://aether.dev/problems/unauthenticated","title":"unauthenticated","status":401,
 "detail":"A valid API key is required. Send it as 'Authorization: Bearer <key>'."}
```

- **No key, or a key the gateway doesn't know.** Both look the same on purpose. Send `Authorization: Bearer aeth_...`; on the Messages API `x-api-key` works too.
- **A provider key sent to the gateway.** Clients hold a *gateway* key; the gateway holds the provider keys.
- **Lite mode after a restart.** Without `AETHER_LITE_DATA_DIR`, keys created through the admin API are gone after a restart. The `AETHER_LITE_BOOTSTRAP_API_KEY` key is registered again at every start.
- **It worked on Compose but not elsewhere.** The Compose stack sets `AETHER_SECURITY_ALLOW_ANONYMOUS=true`; nowhere else does. See [authentication](security.md#authentication).

## 401 on `/admin/*`

The admin API wants `X-Aether-Admin-Key: <AETHER_ADMIN_API_KEY>`. If `AETHER_ADMIN_API_KEY` is empty in full mode, every admin request is refused. In lite mode an unset key is replaced by a generated one that lasts until restart; it is printed once at startup on the unscrubbed `AETHER ADMIN KEY: ...` line, so you can copy it from the logs. Set `AETHER_ADMIN_API_KEY` yourself to keep the same key across restarts.

## 403 `ip_not_allowed` and `policy_denied`

- **`ip_not_allowed`**: the key has an [IP allowlist](security.md#per-key-ip-allowlists) and the caller's address isn't on it. Behind a load balancer, set `AETHER_SECURITY_TRUSTED_PROXIES` so the gateway reads the client address from `X-Forwarded-For` instead of seeing the proxy's.
- **`policy_denied`**: a [policy rule](security.md#policy-rules) matched; `X-Aether-Policy-Rule` names it.

## 400 `unknown_route`

```json
{"title":"unknown_route","status":400,"detail":"No route configured for model nope"}
```

`model` must be a route **alias** from `routing.yaml`, not an upstream model name. List the live aliases with `GET /admin/routes`. In the lite image the aliases are `echo`, `gpt`, `gemini` and `claude`; the Compose stack's are in `routing.docker.yaml`. A route added to the file needs `POST /admin/routes/reload` (or a restart) before it exists.

## `X-Aether-Cache: BYPASS` when you expected a hit

`BYPASS` means the cache was not consulted. The reasons:

- The request sent `X-Aether-No-Cache` (any value).
- The request has `tools`.
- `temperature` is above `0.3`.
- The route has `cache.enabled: false`.

`MISS` means it was consulted and had nothing: the prompt differs (exact match is on the whole request), the entry expired (`cache.ttl`), or, in lite mode, the process restarted. A semantic near-match needs the full stack, `cache.semantic: true` and a loaded embedding model (next section). See [Caching](caching.md) and [response headers](api.md#response-headers).

## The semantic cache is off

Paraphrases that used to return `SEMANTIC_HIT` return `MISS`, while identical requests still return `EXACT_HIT`. The gateway started without its embedding model, or was told not to use it. Ask it:

```bash
curl http://localhost:8080/actuator/health/semantic-cache
# {"components":{"semanticCache":{"details":{"state":"unavailable","semanticMatching":false,"retrying":true},"status":"UP"}},"status":"UP"}
```

| `state` | Meaning | What to do |
|---|---|---|
| `ready` | The model is loaded | Nothing; the miss has another cause (threshold, `cache.semantic: false`, entry expired) |
| `loading` | First attempt in progress | Wait a few seconds |
| `unavailable` | The model could not be loaded; the gateway retries in the background | Read the startup warning `The semantic cache is off: ...` for the cause. Usually the host cannot reach GitHub: use the full-mode image, which carries the model, or set `AETHER_CACHE_EMBEDDING_MODEL_DIR` or `AETHER_CACHE_EMBEDDING_MIRROR_URL` ([the embedding model](production.md#the-embedding-model)). It turns on by itself once a retry succeeds |
| `refused` | A model file did not match the SHA-256 the release pins. Not retried | Read the `ERROR` line: it names the file, where it came from, and both checksums. Replace the file with a verified copy and restart. If it came from a mirror or a shared volume, find out how it changed |
| `disabled` | Lite mode, or `AETHER_CACHE_SEMANTIC_ENABLED=false` | Expected |

The cause is in the log only, not in the health response. Responses stored while the model was missing stay exact-match entries until they expire.

If the gateway refuses to start with `aether.cache.semantic.required is true and the embedding model could not be loaded`, the same causes apply; unset `AETHER_CACHE_SEMANTIC_REQUIRED` to start without the model.

## 429 refusals

| `title` / `type` | Cause | What to do |
|---|---|---|
| `type` `quota_exceeded`, title `rps_exceeded` | Key's requests-per-second limit | Back off, or raise the key's limit |
| `quota_exceeded` / `concurrency_exceeded` | Key's concurrent-request cap | Fewer parallel calls, or a higher cap |
| `quota_exceeded` / `budget_exceeded` | Key's monthly token budget is used up (`X-Aether-Quota-Remaining` shows what is left) | Raise the budget with the admin API, or wait for the month to roll over |
| `quota_exceeded` / `quota_store_unavailable` | Redis is unreachable; quota checks fail closed | Fix Redis (full mode) |
| `customer_budget_exceeded` | [Per-customer budget](cost.md#per-customer-monthly-budgets) for `X-Aether-Customer-Id` | Raise it, or wait for the month |
| `ip_rate_limited` | Anonymous request over `AETHER_SECURITY_ANONYMOUS_IP_RPS_LIMIT` per IP | Send an API key |
| `key_paused_anomaly` | [Spend anomaly](security.md#spend-anomaly-alerts) block paused the key | Review the spend, then unpause through the admin API |
| `session_budget_exceeded`, `session_turn_limit`, `run_budget_exceeded`, `run_step_limit`, `tool_loop_detected` | [Agent session and run guards](agents.md#agent-sessions-and-runaway-guards) | Expected for runaway agents; raise the limits if the run is legitimate |

A `429` that comes from the *provider* is not one of these: the gateway retries it and fails over to the next provider in the chain. If every provider is rate limited, you get `502 no_healthy_provider`, with a `Retry-After` header when the providers said [how long to wait](routing.md#when-a-provider-says-how-long-to-wait). Until that wait is over, for `10s` at most by default, further requests try the route's other providers first; the provider appears in their attempts as `waiting_retry_after`, and in `aether_gateway_provider_passed_over_total`.

## 413 payload too large

- **Plain `413` with `"error":"Content Too Large"`**: the request body is over `AETHER_MAX_REQUEST_BODY` (default `16MB`). Raise it, or send less.
- **`attachments_too_large`**: inline images and documents together exceed `AETHER_ATTACHMENTS_MAX_BYTES` (default 10 MiB). Keep `AETHER_MAX_REQUEST_BODY` comfortably above it, since base64 is about a third larger than the decoded bytes. See [images and documents](api.md#images-and-documents).
- **`tool_result_too_large`, `images_too_large`, `too_many_messages`**: the key's [payload limits](cost.md#payload-limits-for-long-agent-conversations) are in `reject` mode. Switch the key to `trim`, or shorten the conversation.

## A 400 stops the failover chain

The gateway fails over on errors that another provider might not have: `408`, `429`, any `5xx`, a timeout, an unreachable host, a lost connection, an unusable response or an open circuit breaker. A `401` or `403` from the provider fails over too: it is about the [gateway's key](routing.md#when-a-provider-refuses-the-gateways-key). Any other `4xx` is the request's fault and would fail everywhere, so it is returned at once and the remaining providers are not tried. `X-Aether-Failover-Chain` lists what was tried. The rule is the same for every provider and is [tabulated in the routing guide](routing.md#which-failures-fail-over).

`content_filtered` means the provider's own safety filter blocked the request or the answer; the message has its reason if it gave one. It is [never taken to another provider](routing.md#when-a-provider-blocks-content).

Other common cases: `content_not_supported` (an attachment the provider can't take), `tool_choice_not_supported` (for example Ollama with a forced tool call), `embeddings_not_supported`, or an `invalid_request` from the provider itself. The [provider support matrix](providers.md) says which features are refused with `400` per provider; route that traffic to an alias whose providers all accept it.

A stream fails over only until its first chunk; after that a failure ends the stream with an `error` event ([routing policy](../design/routing-policy.md)).

## A provider keeps failing with a 502 or 504 code

These codes describe a provider that did not give a usable answer. All are retried and failed over, so a client only sees them in the `error` event of a stream that broke after its first chunk; otherwise look for them as `error.type` on the attempt spans and in the audit log.

| Code | Cause |
|---|---|
| `502 provider_unreachable` | DNS, connection or TLS failure to the provider's `baseUrl`, or the connection was closed before any response |
| `504 provider_timeout` | The provider accepted the request and did not answer within its [limit](routing.md#timeouts). The message names the provider and the limit, for example `Provider openai did not answer within 5m (timeouts.response)` |
| `502 provider_invalid_response` | A `200` with an empty body, a body that is not the provider's JSON (often a proxy's HTML error page), or a stream chunk that cannot be parsed. Check that `baseUrl` points at the API and not at a login page or load balancer |
| `502 provider_connection_lost` | The connection dropped while the response or stream was being read, or a stream ended without its finish reason or closing event. Typically an idle timeout on a proxy between the gateway and the provider |

Since 1.6.0: `provider_timeout`, `provider_invalid_response` and `provider_connection_lost` are new. Up to 1.6.0 a timeout and a malformed body were both `502 provider_unreachable`, and a stream lost part-way was a `provider_error` with status `200`. A dashboard or alert keyed on `provider_unreachable` needs the three new codes added to see the same failures. In the same release `408` and every `5xx` started failing over for every provider, and embeddings started failing over on connection failures; the [routing guide](routing.md#since-160) has the full list.

## A request ends with `504 provider_timeout`

The request ran out of time: either the last provider tried did not answer within its limit, or the whole request used up its budget (`timeouts.request`, ten minutes by default). The message says which, and `X-Aether-Failover-Chain` lists the providers that were tried. Up to 1.6.0 nothing was cut and these requests hung instead.

| The message names | Meaning | What to do |
|---|---|---|
| `timeouts.response` | A non-streamed call took longer than the limit (default `5m`) | For a model that is slow and not stuck, raise `response` on the route or the provider. Long answers are better streamed: a stream is bounded by its pauses, not its length |
| `timeouts.firstChunk` | A stream sent nothing for that long (default `5m`) | Raise `firstChunk` for reasoning models that think before they answer |
| `timeouts.streamIdle` | A stream stopped in the middle (default `2m`). The client sees this as the final `error` event | Usually the provider or a proxy in between. Raise `streamIdle` only if the model really pauses that long |
| `timeouts.request` | The request ran out of time across all its attempts (default `10m`) | Shorten the per-attempt limits so a slow provider leaves time for the next one, or raise `request` |

A provider that times out is not tried a second time for that request: the next one in the chain is tried at once, so a silent provider costs one limit. With the defaults that is five minutes. For routes that serve interactive traffic, set limits that match the model, seconds and not minutes ([Fast failover](routing.md#fast-failover)). A client that reads a stream slowly does not cause a timeout: the limits count only the time the gateway spent waiting for the provider. All of this is in the [routing guide](routing.md#timeouts).

A connection that could not be opened within `connect` (default `5s`) is `502 provider_unreachable`, not a timeout.

## Provider authentication failures

| Response | Cause |
|---|---|
| `provider_auth_failed` with status `401` or `403`: in the gateway log as `refused the gateway's credentials`, on the attempt span, and in `aether_gateway_provider_auth_failures_total`. The client is served by the next provider, or gets `502 no_healthy_provider` | The env var named by the provider's `apiKeyEnvVar` holds a wrong or revoked key *on the gateway*, its Azure or Vertex token exchange was refused, or the key has no access to that model. The log line ends with the provider's own error code when it sent one: `invalid_api_key` or `API_KEY_INVALID` is a bad key, `permission_error` or `AccessDeniedException` a key without access. Environment changes need a restart; a `routing.yaml` reload does not re-read the environment |
| The client itself gets `401` or `403` `provider_auth_failed` | The [caller's own provider key](security.md#bring-your-own-provider-key) was refused. Replace the stored credential its API key is mapped to |
| `401 provider_credentials_missing`, or `X-Aether-Failover-Chain` shows a provider was passed over | The gateway has [no credentials](providers.md#missing-credentials) for that provider: the variable its `apiKeyEnvVar` (or its type's default) names is unset or blank, its `credentialsRef` does not resolve, or Bedrock or Vertex found no [cloud credentials](security.md#cloud-credentials-for-bedrock-and-vertex). The startup log has one `WARN` per provider naming the variable, and `GET /admin/providers/health` shows `"credentials": "missing"` with the same detail |
| The gateway does not start: `Provider credentials are missing and aether.routing.fail-on-missing-credentials is true` | The message lists each provider and the variable or stored credential it lacks. Set them, or remove the provider from `routing.yaml` |
| `502 provider_auth_unavailable` | The credential source could not be reached or failed (metadata endpoint, token URL); retryable, so the chain moves on |
| `502 provider_unreachable` | DNS, connection or TLS failure to the provider's `baseUrl`; retryable |

For [stored credentials](security.md#stored-provider-credentials) (`credentialsRef`), `AETHER_CREDENTIALS_MASTER_KEY` must be set or those providers fail.

## Reload errors

`POST /admin/routes/reload` validates the whole file before switching; on any error the previous policy keeps serving.

- **`400` "base URL resolves to a private/reserved address"**: SSRF protection. A provider's `baseUrl` may not resolve to loopback, RFC 1918, link-local or unique-local addresses, which includes `localhost` and Docker or Kubernetes service names, unless its host is in `AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS`. The same error at startup stops the gateway. For a model you host yourself, add the host exactly as `baseUrl` spells it (`localhost` does not cover `127.0.0.1`) and restart; the list is not re-read on reload. See [self-hosted models](providers.md#self-hosted-models-ollama-vllm-and-others).
- **Startup fails with "`aether.security.allowed-provider-hosts` ... entry ... is not a host name, IP address or CIDR range"**: the list takes hosts only. Remove the scheme, port and path (`ollama`, not `http://ollama:11434`). A host name with an underscore is refused too, because a `baseUrl` with one cannot be parsed; rename the service with a hyphen.
- **`400` "Provider '...' of type '...' requires '...'"**: the provider lacks a setting its type cannot load without, for example `baseUrl` on `ollama`, `openai-compatible` or `mock` (a provider with no `type` is `mock`), or `region` on `bedrock`. The message says what the setting is for; [Required settings per provider type](providers.md#required-settings-per-provider-type) lists them all. `Route '...' chain member N requires 'model'` is the same check for routes.
- **`400` "placeholder ${...} is refused"** or **"has no value"**: a [placeholder in `routing.yaml`](routing.md#placeholders-in-routingyaml) names a variable that is not set and has no default, or one the gateway will not expand because it holds, or is named like, a credential. The message names the setting and the rule; it never shows a value.
- **`400` "host could not be resolved"** on a reload: a typo in `baseUrl`, or no DNS from the gateway's network. A reload refuses a host it cannot resolve.
- **`WARN` "base URL host could not be resolved ... kept but unverified"** at startup, and requests skipping that provider with `provider_unreachable`: the same cause, but [starting does not depend on DNS](providers.md#when-a-provider-host-does-not-resolve). The provider is called once its host resolves and its addresses pass the check; `GET /admin/providers/health` shows `"address": "unverified"` until then.
- **`401`**: missing or wrong `X-Aether-Admin-Key`.
- **A change that doesn't show up** in lite mode with `-v ./routing.yaml:/app/config/routing.yaml`: your editor replaced the file rather than writing it in place, so the container still sees the old one. Restart the container, or mount a directory and point `ROUTING_CONFIG_PATH` at the file inside it.

The same validation runs at startup, where a bad file stops the gateway from starting; check `docker logs`.

## A test with the TestKit fails

A request no script matches, a request no recording matches, a cassette that was not written and a context that does not start each have their own message. The [TestKit in Spring tests troubleshooting table](testkit-spring.md#troubleshooting) lists them with what to do, and [when a recording is refused](testkit-spring.md#when-a-recording-is-refused) covers masked values.

## Still stuck

Check `GET /actuator/health` and the [metrics and logs](observability.md), then open an issue at [github.com/Ashish-CodeJourney/aether-gateway](https://github.com/Ashish-CodeJourney/aether-gateway/issues) with the request, the full error body and the `X-Aether-*` headers.
