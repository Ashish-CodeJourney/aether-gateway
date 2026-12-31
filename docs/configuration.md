---
title: Configuration reference
description: "Every setting the gateway reads at startup, grouped by area: the Spring property, its environment variable, the default and what it means."
sidebar:
  order: 6
---

Every setting the gateway reads at startup, grouped by area. Each one is a Spring property; the environment variable next to it sets it. Any property can also be set through Spring Boot's relaxed binding (for example `aether.session.tool-loop-threshold` as `AETHER_SESSION_TOOL_LOOP_THRESHOLD`), and properties with no dedicated variable below are set that way. Durations use ISO-8601 (`PT5M`).

Not listed here: the settings of the `mock-provider` test server and of the benchmark harness (`AETHER_BENCH_RESULTS_DIR`), which are for local testing only; provider credentials, whose variable names you choose in `routing.yaml` (see [routing policy](/docs/design/routing-policy)); and the cloud SDK variables read by `credentials: default` (see [cloud credentials](/docs/guides/security/#cloud-credentials-for-bedrock-and-vertex)). The [Spring Boot starter](/docs/spring-boot-starter/) has its own `aether.*` properties, documented on its page.

## Server, storage and mode

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `GATEWAY_PORT` | `server.port` | `8080` | HTTP port |
| `AETHER_MAX_REQUEST_BODY` | `spring.http.codecs.max-in-memory-size` | `16MB` | Largest request body the gateway buffers |
| `GATEWAY_DB_URL` | `spring.datasource.url` | `jdbc:postgresql://localhost:5432/aether` | Postgres JDBC URL (full mode) |
| `GATEWAY_DB_USER` / `GATEWAY_DB_PASSWORD` | `spring.datasource.username` / `password` | `postgres` / `postgres` | Postgres credentials (full mode) |
| `SPRING_DATA_REDIS_HOST` / `SPRING_DATA_REDIS_PORT` | `spring.data.redis.host` / `port` | `localhost` / `6379` | Redis (full mode) |
| `SPRING_PROFILES_ACTIVE=lite` | `aether.mode` | `full` | `lite` runs one process with no Postgres, Redis or ONNX model (see [lite mode](/docs/design/lite-mode)). `GET /actuator/info` reports the mode |
| `ROUTING_CONFIG_PATH` | `aether.routing.config-path` | `routing.yaml` | Routes and providers file. Its text values may use [`${NAME}` and `${NAME:default}`](/docs/guides/routing/#placeholders-in-routingyaml), resolved from the environment |
| `AETHER_SECURITY_ALLOWED_ROUTING_PLACEHOLDERS` | `aether.security.allowed-routing-placeholders` | *(empty)* | Comma-separated names of the only variables a [`${NAME}` placeholder in `routing.yaml`](/docs/guides/routing/#placeholders-in-routingyaml) may use. Empty: any variable that is not a credential, not named like a secret and not one of the gateway's own settings. It cannot allow a credential. Read at startup |
| `AETHER_ROUTING_FAIL_ON_MISSING_CREDENTIALS` | `aether.routing.fail-on-missing-credentials` | `false` | What to do when a provider in `routing.yaml` has [no credentials](/docs/guides/providers/#missing-credentials): a key variable that is unset or blank, or a stored credential that does not resolve. `false`: start, log one warning per provider, and pass that provider over at request time. `true`: refuse to start, and reject a reload with 400, naming every such provider and variable. Recommended `true` in production |
| `COST_MODEL_CONFIG_PATH` | `aether.cost-model.config-path` | `cost-model.yaml` | Prices file |
| `POLICIES_CONFIG_PATH` | `aether.policies.config-path` | `policies.yaml` | [Policy rules](/docs/guides/security/#policy-rules) file |
| `AETHER_REQUEST_LOG_PARTITION_MONTHS_AHEAD` | `aether.request-log.partition-months-ahead` | `6` | Months of `request_log` partitions kept created ahead of the current one (full mode). The table has no default partition, so running out stops request logging |
| `AETHER_REQUEST_LOG_QUEUE_CAPACITY` | `aether.request-log.queue-capacity` | `50000` | Request-log rows held in memory until they are written, 1 to 10,000,000. A row that finds the queue full is [dropped and counted](guides/observability.md#request-log-delivery). A full default queue takes some tens of MB |
| `AETHER_REQUEST_LOG_BATCH_SIZE` | `aether.request-log.batch-size` | `500` (`100` in lite mode) | Most rows written in one transaction, 1 to 2,000 |
| `AETHER_REQUEST_LOG_FLUSH_INTERVAL` | `aether.request-log.flush-interval` | `100ms` | The longest a row waits for others to be written with, `0s` to `1m`. `0s` writes at once; a number without a unit is in milliseconds |
| `AETHER_REQUEST_LOG_SHUTDOWN_WAIT` | `aether.request-log.shutdown-wait` | `5s` | The longest a shutdown waits, after requests have given back their quota, for queued rows to be written. A number without a unit is in seconds. Must be longer than zero, or the gateway does not start; more than a day counts as a day. Must fit into the pod's [grace period](design/kubernetes-deployment.md#the-graceful-drain-chain) |

## Lite mode

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_LITE_DATA_DIR` | `aether.lite.data-dir` | *(empty)* | Empty keeps every store in memory; a directory persists them to one SQLite file there |
| `AETHER_LITE_BOOTSTRAP_API_KEY` | `aether.lite.bootstrap-api-key` | *(none)* | Registered at startup as a working API key |
| `AETHER_LITE_REQUEST_LOG_CAPACITY` | `aether.lite.request-log.capacity` | `10000` | Most recent requests kept for the request explorer and `/admin/usage` |
| `AETHER_SHADOW_RETENTION_DAYS` | `aether.shadow.retention-days` | `30` | Days of [shadow records](guides/routing.md#shadow-traffic) kept, in every mode; older ones are deleted at startup and daily (at least 2) |
| — | `aether.lite.mcp-tool-calls.capacity` | `10000` | Most recent MCP tool calls kept in memory |
| `AETHER_LITE_CACHE_MAX_ENTRIES` | `aether.lite.cache.max-entries` | `10000` | Exact-match cache entry limit |
| `AETHER_LITE_CACHE_MAX_BYTES` | `aether.lite.cache.max-bytes` | `67108864` | Exact-match cache size limit in bytes |
| `AETHER_LITE_MAX_TRACKED_IPS` | `aether.lite.max-tracked-ips` | `100000` | Client IPs tracked by the anonymous per-IP rate limiter |

## Security and admin

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_ADMIN_API_KEY` | `aether.admin.api-key` | *(empty)* | Key for `/admin/**` (`X-Aether-Admin-Key`). Empty rejects every admin request; in lite mode a key is generated for that run instead (its startup log line masks the key, so set this explicitly) |
| `AETHER_ADMIN_CONSOLE_ORIGIN` | `aether.admin.console-origin` | `http://localhost:5173` | Browser origin of the operator console, the only origin allowed CORS access to `/admin/**` |
| `AETHER_SECURITY_ALLOW_ANONYMOUS` | `aether.security.allow-anonymous` | `false` | Serve requests with no API key, or an unknown one. Such requests are unmetered and use your provider credentials; for local demos only |
| `AETHER_SECURITY_ANONYMOUS_IP_RPS_LIMIT` | `aether.security.anonymous-ip-rps-limit` | `5` | Requests per second per client IP on the anonymous path. Requests with a real API key use the key's own limit instead |
| `AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS` | `aether.security.allowed-provider-hosts` | *(empty)* | Comma-separated host names, IP addresses and CIDR ranges a provider `baseUrl` may use even though they are loopback or private, for [self-hosted models](/docs/guides/providers/#self-hosted-models-ollama-vllm-and-others). A host name is trusted as written; an address or range must cover every private address the host resolves to. Link-local and cloud metadata addresses (`169.254.0.0/16`, `fe80::/10`, `fd00:ec2::254`, `fd00:ec2::23`) are refused whatever is listed. Read at startup, not on reload. Empty: every private provider address is refused. The check runs at load and again while the gateway runs; a host that [does not resolve at startup](/docs/guides/providers/#when-a-provider-host-does-not-resolve) does not stop the gateway |
| `AETHER_SECURITY_TRUSTED_PROXIES` | `aether.security.trusted-proxies` | *(empty)* | Comma-separated addresses or CIDR blocks of your reverse proxies. Only a connection from one of these has its `X-Forwarded-For` or RFC 7239 `Forwarded` header believed; the client address is then the rightmost hop that is not a trusted proxy. Used by [per-key IP allowlists](/docs/guides/security/#per-key-ip-allowlists) and the anonymous per-IP limit. Empty: the connection's own address is always used |

## Requests, quotas and cache

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_ATTACHMENTS_MAX_BYTES` | `aether.attachments.max-bytes` | `10485760` | Decoded bytes of inline images and documents one request may carry; over it, `413 attachments_too_large` |
| `AETHER_QUOTA_ASSUMED_MAX_OUTPUT_TOKENS` | `aether.quota.assumed-max-output-tokens` | `500` | Output tokens assumed when reserving quota for a request that sets no `max_tokens` |
| `AETHER_QUOTA_LEASE` | `aether.quota.lease` | `5m` | How long the concurrency slot and the customer-budget hold of a request stay taken after its gateway died, or could not reach the quota store when the request ended. A running gateway renews them four times as often, so this does not limit how long a request may take. From `10s` to `1h`, or the gateway does not start; the same on every replica. Shorter frees slots sooner after a crash; longer tolerates a longer outage of Redis before the slots of requests still running stop counting |
| `AETHER_QUOTA_SHUTDOWN_WAIT` | `aether.quota.shutdown-wait` | `3s` | The longest a shutdown waits, after the web server has stopped, for requests that were cut to give back their quota. Must be longer than zero, or the gateway does not start; more than a day counts as a day. Must fit into the pod's [grace period](design/kubernetes-deployment.md#the-graceful-drain-chain) |
| `AETHER_SESSION_TOOL_LOOP_THRESHOLD` | `aether.session.tool-loop-threshold` | `5` | Repeats of the same tool call that count as a loop in an [agent session](/docs/guides/agents/#agent-sessions-and-runaway-guards); `0` turns detection off |
| `AETHER_CACHE_DEFAULT_THRESHOLD` | `aether.cache.default-threshold` | `0.94` | Similarity a semantic cache hit needs on routes whose `cache.threshold` is not set |
| `AETHER_CACHE_SEMANTIC_ENABLED` | `aether.cache.semantic.enabled` | `true` | `false` turns semantic matching off on every route (full mode): caching is exact-match only and the embedding model is neither loaded nor downloaded |
| `AETHER_CACHE_SEMANTIC_REQUIRED` | `aether.cache.semantic.required` | `false` | `true` refuses to start when the [embedding model](/docs/guides/production/#the-embedding-model) cannot be loaded. `false` starts with semantic matching off and retries in the background |
| `AETHER_CACHE_SEMANTIC_RETRY_BACKOFF` | `aether.cache.semantic.retry-backoff` | `PT30S` | Wait before the first background retry of a model that could not be loaded; it doubles each time, up to 10 minutes |
| `AETHER_CACHE_EMBEDDING_MODEL_DIR` | `aether.cache.embedding.model-dir` | empty (`/opt/aether/embedding-model` in the full-mode image) | Directory holding `model.onnx` and `tokenizer.json`. When set, the gateway reads the model from there and makes no network connection for it. The files must match the checksums the release pins |
| `AETHER_CACHE_EMBEDDING_MIRROR_URL` | `aether.cache.embedding.mirror-url` | empty | Base URL to download `model.onnx` and `tokenizer.json` from instead of their pinned sources, when no model directory is set. The same checksums apply |
| `AETHER_CACHE_ONNX_RESOURCE_CACHE_DIR` | `aether.cache.onnx-resource-cache-dir` | `/tmp/aether-onnx-cache` | Where a downloaded embedding model is kept (full mode). Not used when `AETHER_CACHE_EMBEDDING_MODEL_DIR` is set, as it is in the full-mode image |

## Upstream timeouts

How long a call to a provider may take before it is given up as `504 provider_timeout` and the request moves on to the next provider. These are the defaults for every provider and route; a provider or a route can set its own in a `timeouts:` block in `routing.yaml` ([Timeouts](/docs/guides/routing/#timeouts)). Values are a number with a unit (`30s`, `2m`, `500ms`) or an ISO-8601 duration (`PT30S`), longer than zero and at most `1h`, exactly as in `routing.yaml`. Anything else stops the gateway from starting, a number without a unit included: `30` is refused, not read as 30 milliseconds. Read at startup.

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_ROUTING_TIMEOUTS_CONNECT` | `aether.routing.timeouts.connect` | `5s` | Opening the connection to a provider. Running out is `502 provider_unreachable` |
| `AETHER_ROUTING_TIMEOUTS_RESPONSE` | `aether.routing.timeouts.response` | `5m` | A call that is not streamed, chat or embeddings: the whole answer |
| `AETHER_ROUTING_TIMEOUTS_FIRST_CHUNK` | `aether.routing.timeouts.first-chunk` | `5m` | A streamed call: its first chunk |
| `AETHER_ROUTING_TIMEOUTS_STREAM_IDLE` | `aether.routing.timeouts.stream-idle` | `2m` | A streamed call: the longest silence between two chunks, counted while the gateway is waiting for the provider |
| `AETHER_ROUTING_TIMEOUTS_REQUEST` | `aether.routing.timeouts.request` | `10m` | One request across all its attempts, retries, the waits between them and failovers included. For a stream, until its first chunk |
| `AETHER_ROUTING_TIMEOUTS_BATCH_TRANSFER` | `aether.routing.timeouts.batch-transfer` | `30m` | A call a batch makes to its provider (uploading input, creating, asking for status, downloading results), in place of `response`. Set here only, not in `routing.yaml` |

The defaults only stop a call that would otherwise hang; routes that serve fast models should set shorter limits of their own ([Fast failover](/docs/guides/routing/#fast-failover)). The Spring Boot starter reads the same `aether.routing.timeouts.*` properties.

### Retries, circuit breakers and bulkheads

How a provider that fails or is busy is treated, for every provider. What each one does is in the [routing guide](/docs/guides/routing/#retries-circuit-breakers-and-bulkheads). Durations are written as the timeouts are and are at most `1h`; numbers are whole numbers. Anything else stops the gateway from starting with a message naming the property. Read at startup.

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_ROUTING_RETRIES_PER_PROVIDER` | `aether.routing.retries.per-provider` | `1` | Times a provider is asked again after a failure that is retried, before the next provider is tried. `0` (no retries) to `10` |
| `AETHER_ROUTING_RETRIES_BACKOFF_BASE` | `aether.routing.retries.backoff-base` | `30ms` | Sets the wait before a retry: random, from nothing up to this doubled for each retry (60ms before the first, 120ms before the second). `0s` retries at once |
| `AETHER_ROUTING_RETRIES_BACKOFF_MAX` | `aether.routing.retries.backoff-max` | `2s` | The longest wait before any retry. Not shorter than `backoff-base` |
| `AETHER_ROUTING_CIRCUIT_BREAKER_WINDOW` | `aether.routing.circuit-breaker.window` | `5` | How many of the latest calls the failure rate is taken over, `1` to `10000` |
| `AETHER_ROUTING_CIRCUIT_BREAKER_MINIMUM_CALLS` | `aether.routing.circuit-breaker.minimum-calls` | `3` | Calls there must have been before the breaker can open. Not more than `window` |
| `AETHER_ROUTING_CIRCUIT_BREAKER_FAILURE_RATE` | `aether.routing.circuit-breaker.failure-rate` | `50` | Percentage of failed calls at which the breaker opens, `1` to `100` |
| `AETHER_ROUTING_CIRCUIT_BREAKER_OPEN_TIME` | `aether.routing.circuit-breaker.open-time` | `5s` | How long an open breaker keeps calls away before it lets some through again |
| `AETHER_ROUTING_CIRCUIT_BREAKER_HALF_OPEN_CALLS` | `aether.routing.circuit-breaker.half-open-calls` | `2` | Calls it then lets through to decide whether the provider is back, `1` to `10000` |
| `AETHER_ROUTING_BULKHEAD_MAX_CONCURRENT_CALLS` | `aether.routing.bulkhead.max-concurrent-calls` | `50` | Calls one provider may have in flight in this process, `1` to `100000` |

The [Spring Boot starter](/docs/spring-boot-starter/#resilience-and-timeouts) reads the same properties with the same defaults.

### Retry-After

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_ROUTING_RETRY_AFTER_MAX_WAIT` | `aether.routing.retry-after.max-wait` | `10s` | The longest wait a provider may ask for (`Retry-After` and its equivalents) and have it honoured. A request waits only when no other provider of its chain can be called; other requests prefer another provider meanwhile, for this long at most. A provider that asks for more is not asked again by the same request. From `0s`, which turns waiting off, to `1h`; the shortest wait other than `0s` is `1ms`. Written as the timeouts are |

A wait counts as a retry, so none is made with `aether.routing.retries.per-provider=0`, and none for a provider whose circuit breaker will still be open. See [When a provider says how long to wait](/docs/guides/routing/#when-a-provider-says-how-long-to-wait). The Spring Boot starter reads the same property.

### Outbound proxy

Calls to providers are made with the JDK's HTTP client, which honours the JVM's standard proxy system properties for every call, streamed or not: `https.proxyHost` and `https.proxyPort`, `http.proxyHost` and `http.proxyPort`, and `http.nonProxyHosts` for hosts that are called directly. Pass them on the command line or in `JAVA_TOOL_OPTIONS`, for example `-Dhttps.proxyHost=proxy.internal -Dhttps.proxyPort=3128 -Dhttp.nonProxyHosts="localhost|*.internal"`. The `HTTP_PROXY` and `HTTPS_PROXY` environment variables are not read. Up to 1.6.0 the gateway ignored the system properties as well.

## Payload limits and tool-result screening

`aether.payload-limits.default` and `aether.tool-screening.default-mode` apply to keys with no setting of their own, and to anonymous traffic. See [payload limits](/docs/guides/cost/#payload-limits-for-long-agent-conversations) and [tool-result screening](/docs/guides/security/#tool-result-screening-prompt-injection).

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_PAYLOAD_LIMITS_DEFAULT_MAX_TOOL_RESULT_BYTES` | `aether.payload-limits.default.max-tool-result-bytes` | *(no limit)* | Largest single tool result |
| `AETHER_PAYLOAD_LIMITS_DEFAULT_MAX_IMAGE_BYTES` | `aether.payload-limits.default.max-image-bytes` | *(no limit)* | Most decoded inline image bytes in one request |
| `AETHER_PAYLOAD_LIMITS_HARD_MAX_MESSAGES` | `aether.payload-limits.hard-max-messages` | `1000` | Most messages any key may allow in one request, even when its own `max_messages` is higher |
| `AETHER_PAYLOAD_LIMITS_DEFAULT_MAX_MESSAGES` | `aether.payload-limits.default.max-messages` | `100` | Most messages in one request |
| `AETHER_PAYLOAD_LIMITS_DEFAULT_ACTION` | `aether.payload-limits.default.action` | `reject` | `reject` (413) or `trim` old tool results and images |
| `AETHER_PAYLOAD_LIMITS_DEFAULT_KEEP_RECENT_TURNS` | `aether.payload-limits.default.keep-recent-turns` | `0` | In `trim` mode, user turns whose tool results are never trimmed |
| `AETHER_TOOL_SCREENING_DEFAULT_MODE` | `aether.tool-screening.default-mode` | `off` | `off`, `flag`, `strip` or `block` for every key |
| — | `aether.tool-screening.keys` | *(none)* | Map of API key id to mode, overriding the default for that key |
| `AETHER_TOOL_SCREENING_CLASSIFIER_MODEL` | `aether.tool-screening.classifier.model` | *(none)* | Route alias of a model that also judges tool results the rules find clean |
| `AETHER_TOOL_SCREENING_CLASSIFIER_TIMEOUT` | `aether.tool-screening.classifier.timeout` | `2s` | Latency budget for one classifier call |
| `AETHER_TOOL_SCREENING_CLASSIFIER_FAIL_MODE` | `aether.tool-screening.classifier.fail-mode` | `open` | `open` lets text pass when the classifier overruns or fails; `closed` reports `classifier_unavailable` |

## MCP gateway

See [MCP gateway](/docs/guides/agents/#mcp-gateway).

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_MCP_ALLOWED_INTERNAL_HOSTS` | `aether.mcp.allowed-internal-hosts` | *(none)* | Comma-separated host names that may be registered as MCP servers even though they resolve to private addresses |
| `AETHER_MCP_MAX_RESPONSE_BYTES` | `aether.mcp.max-response-bytes` | `10485760` | Largest `tools/call` or `tools/list` response relayed; larger ones become a JSON-RPC error |
| `AETHER_MCP_PII_SCREENING` | `aether.mcp.pii-screening` | `false` | Apply each key's PII policy to MCP tool arguments and results |

## Receipts

Signed cost and savings receipts, off by default. See [signed receipts](/docs/guides/cost/#signed-cost-and-savings-receipts).

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_RECEIPTS_ENABLED` | `aether.receipts.enabled` | `false` | Attach a receipt to every key's responses |
| — | `aether.receipts.keys` | *(none)* | Map of API key id to `true`/`false`, overriding `aether.receipts.enabled` for that key (`anonymous` for unauthenticated traffic) |
| — | `aether.receipts.signing-keys` | *(none)* | Map of key id to an Ed25519 key pair, `<pkcs8-base64>.<x509-base64>`. Every key listed is published at `/.well-known/aether-receipt-keys`. With receipts on and none set, an ephemeral key is generated at startup and its receipts cannot be verified after a restart |
| `AETHER_RECEIPTS_IN_BODY` | `aether.receipts.in-body` | `false` | Also put a non-streamed `/v1/chat/completions` response's receipt in its body as `aether.receipt` (it is always in `X-Aether-Receipt`) |
| `AETHER_RECEIPTS_ACTIVE_KEY_ID` | `aether.receipts.active-key-id` | *(none)* | The signing key that signs new receipts; required when `aether.receipts.signing-keys` is set |

## Provider credentials

Encrypted provider credentials managed through the admin API, off until a master key is set. See [stored provider credentials](/docs/guides/security/#stored-provider-credentials).

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_CREDENTIALS_MASTER_KEY_SOURCE` | `aether.credentials.master-key-source` | `env` | Where the current master key comes from: `env` (`AETHER_CREDENTIALS_MASTER_KEY`), `file` (`AETHER_CREDENTIALS_MASTER_KEY_FILE`) or `aws-kms` (a KMS-wrapped key unwrapped once at startup). An unknown value fails startup |
| `AETHER_CREDENTIALS_MASTER_KEY_FILE` | `aether.credentials.master-key-file` | *(none)* | With source `file`: path of a file holding the Base64 key, e.g. a mounted Kubernetes or Docker secret. Missing or empty fails startup |
| `AETHER_CREDENTIALS_KMS_WRAPPED_MASTER_KEY` | `aether.credentials.kms.wrapped-master-key` | *(none)* | With source `aws-kms`: Base64 `CiphertextBlob` of the 32-byte master key, from `aws kms encrypt` or `aws kms generate-data-key` |
| `AETHER_CREDENTIALS_KMS_REGION` | `aether.credentials.kms.region` | *(none)* | With source `aws-kms`: the KMS region. Credentials come from the standard AWS chain (env, profile, web identity, container or instance role) and need `kms:Decrypt` |
| `AETHER_CREDENTIALS_KMS_KEY_ID` | `aether.credentials.kms.key-id` | *(none)* | With source `aws-kms`: optional key id, ARN or alias the blob must have been encrypted under |
| `AETHER_CREDENTIALS_KMS_ENDPOINT` | `aether.credentials.kms.endpoint` | *(none)* | With source `aws-kms`: optional endpoint override (VPC endpoint, LocalStack); default `https://kms.<region>.amazonaws.com/` |
| `AETHER_CREDENTIALS_CACHE_TTL` | `aether.credentials.cache-ttl` | `PT30S` | How long a decrypted credential and a key's provider-key mapping are kept in memory before the database is read again. A rotate, delete or mapping change on the same instance applies at once; other instances see it within this TTL. `PT0S` reads on every call |
| `AETHER_CREDENTIALS_MASTER_KEY` | `aether.credentials.master-key` | *(none)* | Base64 of a 32-byte AES-256 key (`openssl rand -base64 32`). Unset: `/admin/provider-credentials` answers 503 and `credentialsRef` providers fail their calls; env-var credentials are unaffected |
| `AETHER_CREDENTIALS_MASTER_KEY_ID` | `aether.credentials.master-key-id` | `primary` | Id stored next to every ciphertext written with the current master key |
| `AETHER_CREDENTIALS_RETIRED_MASTER_KEYS` | `aether.credentials.retired-master-keys` | *(none)* | Comma-separated `id:base64` keys that only decrypt, kept during a master-key rotation until `POST /admin/provider-credentials/re-encrypt` has moved every row to the current key |

## Providers

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_PROVIDERS_ANTHROPIC_DEFAULT_MAX_TOKENS` | `aether.providers.anthropic.default-max-tokens` | `4096` | `max_tokens` sent to Anthropic-format providers (Anthropic, Bedrock, Vertex Anthropic) when the request sets none |
| `AETHER_PROVIDERS_ANTHROPIC_AUTO_CACHE_SYSTEM_MIN_CHARS` | `aether.providers.anthropic.auto-cache-system-min-chars` | `0` | System prompts at least this long get a prompt-cache breakpoint; `0` is off |
| `AETHER_VERTEX_TOKEN_HOSTS` | — | *(none)* | Extra hosts trusted as Google token endpoints in credential files, comma-separated |
| `AETHER_AZURE_TOKEN_HOSTS` | — | *(none)* | Extra hosts trusted as Microsoft Entra ID authorities for `azure-openai` client-secret auth (via `AZURE_AUTHORITY_HOST`), comma-separated |
| `AZURE_OPENAI_API_KEY`, `AZURE_TENANT_ID`, `AZURE_CLIENT_ID`, `AZURE_CLIENT_SECRET`, `AZURE_AUTHORITY_HOST`, `IDENTITY_ENDPOINT`, `IDENTITY_HEADER` | — | *(none)* | Default credential variables of an `azure-openai` provider; see [Azure OpenAI](guides/providers.md#azure-openai) |

## Batch API

See [Batch API](/docs/guides/api/#batch-api). Provider-side batch settings (`batchBucket` for Vertex, `batchStorageUri` and `batchRoleArn` for Bedrock) go on the provider in `routing.yaml`.

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_BATCHES_POLLER_ENABLED` | `aether.batches.poller-enabled` | `true` | Set `false` to stop the background poller; batches then settle only when retrieved or downloaded |
| `AETHER_BATCHES_POLL_INTERVAL` | `aether.batches.poll-interval` | `PT1M` | Delay between poller passes |
| `AETHER_BATCHES_POLL_INITIAL_DELAY` | `aether.batches.poll-initial-delay` | `PT30S` | Delay after startup before the first pass |
| `AETHER_BATCHES_POLL_BATCH_SIZE` | `aether.batches.poll-batch-size` | `100` | Most unsettled batches refreshed per pass, oldest first |

## Prompt evaluation

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_EVALUATION_API_KEY` | `aether.evaluation.api-key` | *(none)* | API key that evaluation cases are sent with and billed to |
| `AETHER_EVALUATION_JUDGE_MODEL` | `aether.evaluation.judge-model` | *(none)* | Route alias that grades `judge` evaluation cases when a run names no `judge_model` |
| `AETHER_EVALUATION_BASE_URL` | `aether.evaluation.base-url` | `http://127.0.0.1:<server port>` | Where the gateway reaches its own chat endpoint to run cases |

## Telemetry

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_TELEMETRY_GENAI_CAPTURE_CONTENT` | `aether.telemetry.genai.capture-content` | `false` | Add prompt and completion text to GenAI spans |

OTLP export uses the standard `OTEL_*` variables; see [OpenTelemetry GenAI traces](/docs/guides/observability/#opentelemetry-genai-traces).

## Budget alerts

See [budget forecasts and alerts](/docs/guides/observability/#budget-forecasts-and-alerts).

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_BUDGET_ALERTS_WEBHOOK_URLS` | `aether.budget-alerts.webhook-urls` | *(none)* | Comma-separated JSON webhook URLs |
| `AETHER_BUDGET_ALERTS_SLACK_WEBHOOK_URLS` | `aether.budget-alerts.slack-webhook-urls` | *(none)* | Comma-separated Slack-compatible webhook URLs |
| `AETHER_BUDGET_ALERTS_THRESHOLDS` | `aether.budget-alerts.thresholds` | `50,80,100` | Budget percentages that trigger an alert |
| `AETHER_BUDGET_ALERTS_FORECAST_ALERT` | `aether.budget-alerts.forecast-alert` | `true` | Also alert when the month-end projection exceeds a budget |
| `AETHER_BUDGET_ALERTS_INITIAL_DELAY` | `aether.budget-alerts.initial-delay` | `PT1M` | Delay after startup before the first evaluation |
| `AETHER_BUDGET_ALERTS_INTERVAL` | `aether.budget-alerts.interval` | `PT5M` | How often thresholds are evaluated |
| `AETHER_BUDGET_ALERTS_MAX_ATTEMPTS` | `aether.budget-alerts.max-attempts` | `4` | Delivery attempts per webhook |
| `AETHER_BUDGET_ALERTS_BACKOFF` | `aether.budget-alerts.backoff` | `PT1S` | First retry delay; doubles each retry |
| `AETHER_BUDGET_ALERTS_TIMEOUT` | `aether.budget-alerts.timeout` | `PT5S` | Timeout of one webhook call |
| `AETHER_BUDGET_ALERTS_ENABLED` | `aether.budget-alerts.enabled` | `true` | Set `false` to stop alerting even with webhooks configured |

## Spend anomaly alerts

See [spend anomaly alerts](/docs/guides/security/#spend-anomaly-alerts). Alerts use the budget alert webhooks above.

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_SPEND_ANOMALY_WINDOW` | `aether.spend-anomaly.window` | `PT5M` | Detection window: a watched key's spend over this period is compared with its baseline |
| `AETHER_SPEND_ANOMALY_BASELINE` | `aether.spend-anomaly.baseline` | `PT24H` | Baseline period before the window, scaled to one window's length |

## Audit export

See [audit export to object storage or OTLP](/docs/guides/observability/#audit-export-to-object-storage-or-otlp).

| Variable | Property | Default | Meaning |
|---|---|---|---|
| `AETHER_AUDIT_ENABLED` | `aether.audit.enabled` | `false` | Turns audit export on |
| `AETHER_AUDIT_SINK` | `aether.audit.sink` | `s3` | `s3`, `gcs`, `azure-blob` or `otlp` |
| `AETHER_AUDIT_S3_ENDPOINT` | `aether.audit.s3.endpoint` | *(required)* | `http`/`https` S3-compatible endpoint, path-style |
| `AETHER_AUDIT_S3_REGION` | `aether.audit.s3.region` | `us-east-1` | SigV4 signing region |
| `AETHER_AUDIT_S3_BUCKET` | `aether.audit.s3.bucket` | *(required)* | Destination bucket |
| `AETHER_AUDIT_S3_ACCESS_KEY_ID` | `aether.audit.s3.access-key-id` | *(required)* | Access key id |
| `AETHER_AUDIT_S3_SECRET_ACCESS_KEY` | `aether.audit.s3.secret-access-key` | *(required)* | Secret access key |
| `AETHER_AUDIT_S3_SESSION_TOKEN` | `aether.audit.s3.session-token` | *(none)* | Session token for temporary credentials |
| `AETHER_AUDIT_GCS_ENDPOINT` | `aether.audit.gcs.endpoint` | `https://storage.googleapis.com` | GCS JSON API endpoint |
| `AETHER_AUDIT_GCS_BUCKET` | `aether.audit.gcs.bucket` | *(required for gcs)* | Destination bucket |
| `AETHER_AUDIT_GCS_AUTH` | `aether.audit.gcs.auth` | `adc` | `adc` (Application Default Credentials) or `none` for emulators |
| `AETHER_AUDIT_AZURE_ENDPOINT` | `aether.audit.azure.endpoint` | `https://<account>.blob.core.windows.net` | Blob service endpoint |
| `AETHER_AUDIT_AZURE_ACCOUNT` | `aether.audit.azure.account` | *(required for azure-blob)* | Storage account name |
| `AETHER_AUDIT_AZURE_CONTAINER` | `aether.audit.azure.container` | *(required for azure-blob)* | Destination container |
| `AETHER_AUDIT_AZURE_ACCOUNT_KEY` | `aether.audit.azure.account-key` | *(required for azure-blob)* | Base64 account key for Shared Key signing |
| `AETHER_AUDIT_OTLP_ENDPOINT` | `aether.audit.otlp.endpoint` | *(required for otlp)* | Full OTLP/HTTP logs URL, for example `http://collector:4318/v1/logs` |
| `AETHER_AUDIT_OTLP_HEADERS` | `aether.audit.otlp.headers` | *(none)* | Comma-separated `name=value` headers, for example an auth token |
| `AETHER_AUDIT_OTLP_MAX_BATCH` | `aether.audit.otlp.max-batch` | `512` | Records per OTLP request |
| `AETHER_AUDIT_PREFIX` | `aether.audit.prefix` | `audit` | Object key prefix |
| `AETHER_AUDIT_INSTANCE_ID` | `aether.audit.instance-id` | host name | Separates the chains of different replicas |
| `AETHER_AUDIT_MAX_RECORDS_PER_FILE` | `aether.audit.max-records-per-file` | `10000` | Seals a file early at this many records |
| `AETHER_AUDIT_BUFFER_CAPACITY` | `aether.audit.buffer-capacity` | `10000` | Records held in memory waiting to be written |
| `AETHER_AUDIT_MAX_ATTEMPTS` | `aether.audit.max-attempts` | `4` | Upload attempts per file |
| `AETHER_AUDIT_BACKOFF` | `aether.audit.backoff` | `PT1S` | First retry delay; doubles each retry |
| `AETHER_AUDIT_CAPTURE_BODIES_FOR_KEYS` | `aether.audit.capture-bodies-for-keys` | *(none)* | Comma-separated API key ids whose redacted bodies are exported |

## Spring Boot starter

Most settings of the [Spring Boot starter](/docs/spring-boot-starter/) are described on its page. This one differs from the gateway's:

| Property | Default | Meaning |
|---|---|---|
| `aether.cost-model.location` | *(none)* | A file of your own prices, as any Spring resource location, in the format of [`cost-model.yaml`](/docs/design/cost-model/). It is asked first; the gateway's price list, built into the starter, prices every model the file leaves out. The gateway server's `aether.cost-model.config-path` names its whole list instead |

## Spring AI

Read by the optional [`aether-spring-ai`](/docs/guides/spring-ai/) module inside an application that embeds the [Spring Boot starter](/docs/spring-boot-starter/), not by the gateway server. Each one is a default for calls that do not set the option themselves; an option with no default is not sent.

| Property | Default | Meaning |
|---|---|---|
| `aether.spring-ai.chat.options.model` | *(none)* | Route alias used by a `ChatModel` call that names no model |
| `aether.spring-ai.chat.options.temperature` | *(none)* | Temperature |
| `aether.spring-ai.chat.options.top-p` | *(none)* | Nucleus sampling |
| `aether.spring-ai.chat.options.top-k` | *(none)* | Top-k |
| `aether.spring-ai.chat.options.max-tokens` | *(none)* | Output token limit |
| `aether.spring-ai.chat.options.stop-sequences` | *(none)* | Stop sequences, comma-separated |
| `aether.spring-ai.chat.options.seed` | *(none)* | Seed |
| `aether.spring-ai.chat.options.frequency-penalty` | *(none)* | Frequency penalty |
| `aether.spring-ai.chat.options.presence-penalty` | *(none)* | Presence penalty |
| `aether.spring-ai.chat.options.parallel-tool-calls` | *(none)* | Whether an answer may hold several tool calls |
| `aether.spring-ai.chat.options.strict-parameters` | *(none)* | `true` refuses a call rather than have a provider ignore one of its options or change its value |
| `aether.spring-ai.embedding.options.model` | *(none)* | Route alias used by an `EmbeddingModel` request that names no model |
| `aether.spring-ai.embedding.options.dimensions` | *(none)* | Embedding size requested from the provider |

## CLI

The [`aether` CLI](/docs/cli/) reads these from the environment of the machine it runs on, not the gateway's:

| Variable | Default | Meaning |
|---|---|---|
| `AETHER_URL` | `http://localhost:8080` | Gateway URL |
| `AETHER_ADMIN_TOKEN` | *(none)* | Admin key; falls back to `AETHER_ADMIN_API_KEY` |
| `AETHER_API_KEY` | *(none)* | API key written into client configuration by `aether setup` |
