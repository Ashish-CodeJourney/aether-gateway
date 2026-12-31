---
title: "Lite mode"
---

Lite mode runs the whole gateway as **one container with no external
dependencies**: no Postgres, no Redis, no ONNX model download. It exists
for trying Aether out and for small deployments that need exactly one
gateway process. The decision and its trade-offs are recorded in
[ADR-010](/docs/adr/lite-mode).

**Lite mode is single-replica.** By default it is also non-durable: API
keys, prompts, the request log and monthly budget counters live in
process memory and are gone after a restart. Set `AETHER_LITE_DATA_DIR`
to a directory (a mounted volume in Docker) and they persist to one
embedded SQLite file instead - see [Durable lite mode](#durable-lite-mode).
Either way, run exactly one replica.

## Running it

```bash
# One container, nothing else:
docker run -p 8080:8080 \
  -e AETHER_LITE_BOOTSTRAP_API_KEY=aeth_try_me \
  -e OPENAI_API_KEY=sk-... \
  ashishvaghelaa/aether-gateway-proxy:lite

# Or build it from this repository:
docker compose -f docker-compose.lite.yml up --build   # or: make lite
```

`:lite` is published with each release; trunk builds are published as
`:edge-lite`.

The image sets `SPRING_PROFILES_ACTIVE=lite` and bundles a default
routing policy, [`aether-gateway/routing.lite.yaml`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/aether-gateway/routing.lite.yaml),
at `/app/config/routing.yaml`:

| Model alias | Provider | Needs |
|---|---|---|
| `echo` | Answers in-process with `Echo: <your message>` | Nothing - no network, no key |
| `gpt` | OpenAI `gpt-4o-mini`, falling back to Gemini | `OPENAI_API_KEY` (and `GEMINI_API_KEY` for the fallback) |
| `gemini` | Gemini `gemini-flash-latest` | `GEMINI_API_KEY` |
| `claude` | Anthropic `claude-haiku-4-5` | `ANTHROPIC_API_KEY` |

To use your own policy, mount it over the default:
`-v ./my-routing.yaml:/app/config/routing.yaml:ro`.

```bash
curl -sS -D - http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer aeth_try_me" -H "Content-Type: application/json" \
  -d '{"model":"echo","messages":[{"role":"user","content":"hello"}]}'
# X-Aether-Cache: MISS ... "content":"Echo: hello"
# Send it again: X-Aether-Cache: EXACT_HIT
```

Outside Docker, the same jar runs lite mode with
`SPRING_PROFILES_ACTIVE=lite ROUTING_CONFIG_PATH=... java -jar gateway-proxy.jar`
(Java 25.0.3 or newer).

## Durable lite mode

```bash
docker run -p 8080:8080 \
  -e AETHER_LITE_DATA_DIR=/data -v aether-lite-data:/data \
  -e AETHER_LITE_BOOTSTRAP_API_KEY=aeth_try_me \
  ashishvaghelaa/aether-gateway-proxy:lite
```

`docker-compose.lite.yml` does exactly this with a `lite-data` named
volume; set `AETHER_LITE_DATA_DIR=` (empty) to run it in memory instead.

With `AETHER_LITE_DATA_DIR` set (property `aether.lite.data-dir`), lite
mode keeps API keys, monthly budget usage and open reservations, prompts
and their aliases, the request log and the exact-match cache in
`$AETHER_LITE_DATA_DIR/aether-lite.db`:

- **One file, WAL mode.** The gateway opens one SQLite connection in
  write-ahead-log mode (`aether-lite.db-wal` and `-shm` sit next to it;
  back up all three, or stop the gateway first). Each store write is one
  transaction.
- **Schema migrations.** The schema is versioned with SQLite's
  `user_version`. On startup the gateway applies every migration newer
  than the file's version, each in its own transaction, so an older data
  file is upgraded in place and a failed migration leaves it untouched.
- **Quota atomicity.** The budget check-and-reserve and the
  reconciliation each run as one transaction under the gateway's single
  database lock, so concurrent requests never over-admit a budget (the
  same 100-requests-against-a-50-token-budget contract test as full
  mode). RPS buckets and concurrency slots stay in memory: they are
  per-second and per-request state with nothing worth keeping across a
  restart.
- **Single replica, single process.** The lock is in-process. Two
  gateways sharing one data directory (two replicas, or an overlapping
  rolling deploy on a shared volume) would each enforce their own view
  and can overspend; this is unsupported. Use `Recreate`.
- **Bootstrap key once.** `AETHER_LITE_BOOTSTRAP_API_KEY` is registered
  on the first start and found again on every later start, never
  duplicated.
- The per-IP anonymous limiter stays in memory.
- **Native access.** The SQLite driver loads a native library. The image
  starts the JVM with `--enable-native-access=ALL-UNNAMED`, so Java 25
  does not warn about it (and later Java versions will not block it). Set
  the same flag if you run the jar yourself in durable mode.
- **Verified in CI.** The lite image smoke test runs
  `.github/scripts/durable-lite-smoke.sh`, which creates a key and caches
  a reply, restarts the container on the same volume, and checks that the
  key, the cached reply and the request log are still there.

## Keys at startup

Lite mode accepts two keys from the environment (in durable mode, keys
created through the admin API survive restarts too):

| Variable | Effect |
|---|---|
| `AETHER_LITE_BOOTSTRAP_API_KEY` | Registered as a working gateway API key at every start, with no limits. Use it to call `/v1/*` without creating a key first. |
| `AETHER_ADMIN_API_KEY` | The admin key, as in full mode. **If it is not set, lite mode generates one for that run.** A WARN line containing `generated an admin key` announces it, and the key itself is printed once on the `AETHER ADMIN KEY: ...` line right after it. That one line is written straight to stdout, so the log secret scrubber leaves it alone; every other line, including anything that logs the key by mistake, is still redacted. Set the variable to keep the same key across restarts. |
| `AETHER_LITE_DATA_DIR` | Unset or empty: every store in memory. A directory: durable lite mode (created if missing). |

Anonymous access stays off by default, exactly as in full mode.

At startup lite mode logs one WARN listing everything below that it does
not support. When it detects Kubernetes (`KUBERNETES_SERVICE_HOST` is
set) the warning is louder and says to keep `replicas: 1` with the
`Recreate` strategy.

`GET /actuator/info` reports the mode: `{"aether":{"mode":"lite"}}`
(`"full"` in full mode).

## Support matrix

| Feature | Full mode | Lite mode |
|---|---|---|
| OpenAI-compatible `/v1/chat/completions` (incl. streaming, tool calling) and `/v1/embeddings` | Yes | Yes |
| Routing, retries, failover, circuit breakers, hot reload | Yes | Yes |
| Circuit breaker hints shared between replicas (ADR-004) | Yes (Redis) | No - one replica, nothing to share |
| Per-key RPS, concurrency and monthly token budgets | Yes, shared by all replicas (Redis) | Yes, per process |
| Per-IP limit for anonymous requests | Yes (Redis) | Yes, per process; the least recently seen of 100,000 tracked IPs is dropped first |
| Quota store outage handling | Fails closed (ADR-005) | In memory: not applicable. Durable: a SQLite error fails the request |
| Agent session caps and tool-loop detection | Yes, shared by all replicas (Redis) | Yes, per process and in memory in both lite variants (idle sessions are swept out after 24 hours); session totals and session limits are **lost on restart**; budget-alert dedupe survives a restart in durable lite mode only |
| Session list and timeline (`/admin/api-keys/{id}/sessions`) | Full history | Only sessions whose requests are still in the request log (ring buffer in memory, or the pruned SQLite table in durable mode) |
| Exact-match cache | Yes (Redis + Postgres) | Yes: 10,000 entries / 64MB by default, LRU, TTL. In memory, or kept in SQLite in durable mode |
| Semantic cache | Yes (pgvector + ONNX) | **No.** Never returns `SEMANTIC_HIT`; a route's `cache.semantic` is ignored |
| API keys and admin API | Yes, durable | In memory: **lost on restart** (see bootstrap key above). Durable: kept in SQLite |
| Prompt registry | Yes, durable | In memory: **lost on restart**. Durable: kept in SQLite |
| Request log, request explorer, `/admin/usage` | Full history (partitioned Postgres table) | **Last 10,000 requests only** (`AETHER_LITE_REQUEST_LOG_CAPACITY`). In memory: lost on restart. Durable: kept in SQLite, oldest pruned past the capacity |
| Monthly budgets | Durable for the month | In memory: **reset on restart**, so a restart can allow overspend. Durable: usage and open reservations kept in SQLite, reserved and reconciled atomically |
| Prometheus metrics, tracing, `/admin/*` console | Yes | Yes |
| More than one replica, overlapping rolling deploys | Yes | **No.** Limits apply per process, so N replicas enforce N times every limit. Never point two gateways at one `AETHER_LITE_DATA_DIR` |
| Moving data to the other mode | - | **No** migration path from lite to full |

The in-memory sizes are tunable: `AETHER_LITE_REQUEST_LOG_CAPACITY`,
`AETHER_LITE_CACHE_MAX_ENTRIES`, `AETHER_LITE_CACHE_MAX_BYTES` and
`AETHER_LITE_MAX_TRACKED_IPS`.

## How it is built

- Each in-memory adapter lives next to its full-mode sibling in the same
  driven-adapter module, in an `inmemory` package:
  `InMemoryApiKeyStore`, `InMemoryQuotaAdapter`,
  `InMemoryIpRateLimitAdapter`, `InMemorySessionGuard` and
  `InMemorySessionLimits` (gateway-quota), `InMemoryExactMatchCache`
  (gateway-cache), `InMemoryPromptRegistry` (gateway-registry) and
  `InMemoryRequestLog` (gateway-observability). ArchUnit keeps those
  packages free of Spring, JDBC and Redis.
- Durable lite mode adds SQLite adapters behind the same ports, in a
  `sqlite` package next to each in-memory one: `SqliteApiKeyStore` and
  `SqliteQuotaAdapter` (gateway-quota), `SqliteExactMatchCache`
  (gateway-cache), `SqlitePromptRegistry` (gateway-registry) and
  `SqliteRequestLog` (gateway-observability). The shared connection,
  WAL setup and migrations live in the `gateway-sqlite` module
  (`SqliteDatabase`, `LiteSchema`). `LiteModeInfrastructureConfig`
  picks `InMemoryStores` or `DurableStores` on whether the data
  directory is set.
- Each port has one contract test suite (`ApiKeyStoreContract`,
  `QuotaContract`, `IpRateLimitContract`, `SessionGuardContract`,
  `SessionLimitsContract`, `ExactMatchCacheContract`,
  `PromptRegistryContract`, `RequestLogContract`). It runs against the
  Postgres/Redis adapter in `integrationTest` and against the in-memory
  adapter in `test`, and against the SQLite adapter in `test` too, so
  all three keep the same behaviour. `DurableLiteModeRestartTest` starts
  the gateway, creates a key and a prompt and caches a response, stops
  it, starts it again on the same directory and checks all of it is
  still there.
- `aether.mode` (set to `lite` by the `lite` profile) selects
  `LiteModeInfrastructureConfig` instead of `FullModeInfrastructureConfig`;
  full mode is the default. `application-lite.yml` excludes the
  DataSource, JDBC, Flyway and Redis auto-configuration, and a Spring
  context test checks that lite mode creates no DataSource, Redis or
  embedding-model bean.
- The acceptance suite runs in both modes:
  `./gradlew :gateway-acceptance-tests:test` (full) and
  `./gradlew :gateway-acceptance-tests:acceptanceTestLite` (lite, skipping
  scenarios tagged `@requires-semantic-cache`). Scenarios only meaningful
  in lite mode are tagged `@lite-only`.

## Limitations and open questions

- **Local providers on the same host.** `ProviderBaseUrlValidator`
  rejects provider base URLs that resolve to loopback or private
  addresses (SSRF protection, F9.3), in lite mode as in full mode. An
  Ollama on `localhost` (or on a private network) is usable once the
  operator lists its host in `aether.security.allowed-provider-hosts`
  (ADR-032); with the default empty list it is still refused.
- **Provider DNS at startup.** The bundled routing policy names real
  provider hosts, and their addresses are resolved and validated when
  the policy loads. A container that cannot resolve DNS fails to start;
  mount a routing policy with only the `echo` provider to run fully
  offline.
- **Budgets and restarts.** In-memory lite mode still resets budget
  counters on restart; durable lite mode (`AETHER_LITE_DATA_DIR`) keeps
  them. Whether to warn louder when budgeted keys run without a data
  directory is open.
- **Durable request log writes share the connection.** Rows are queued
  and written in batches in the background, as in full mode
  ([delivery](../guides/observability.md#request-log-delivery)), but
  requests that need the SQLite file wait while a batch is written: some
  6 ms for the 100 rows of a full one.
- **Image size.** The lite image is the full image plus two config
  files: same glibc base, and the ONNX runtime jars are still on the
  classpath, although never loaded. A slimmer lite image would need a
  separate jar without the embedding dependency.
- **Bare jar.** Running the jar directly still needs
  `ROUTING_CONFIG_PATH` and `COST_MODEL_CONFIG_PATH`; only the image
  bundles defaults.
- Kubernetes manifests (`k8s/`) stay full-mode only.
