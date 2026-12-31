---
title: Production checklist
description: "What to change before exposing the gateway: auth and the admin key, TLS, Postgres and Redis, secrets, replicas, observability, backups and upgrades."
---

Work through this list before real traffic reaches the gateway. The shipped Compose file and `k8s/` manifests are demo and proof-test setups; each item says what to change. Items that name a Helm value refer to the [chart](deploying.md#helm-chart), whose defaults already cover the security context, probes and graceful drain. How to deploy is in [Deploying](deploying.md).

## Mode

- [ ] **Run full mode** (the default image tag, not `:lite`; `mode: full` in the Helm chart) for more than one replica, the semantic cache, or state you can't lose. Lite mode enforces limits per process, and without `AETHER_LITE_DATA_DIR` it forgets keys, prompts, the request log and budgets on restart ([Lite mode](../design/lite-mode.md)).
- [ ] **Run the jar on Java 25.0.3 or newer** if you run it without the image. The first Java 25 release (25+36) has a timer bug: a short sleep may never wake, so a request can hang. The images bring a current Java 25.
- [ ] **Pin an exact image version** (`ashishvaghelaa/aether-gateway-proxy:1.7.0`), not `latest` or `edge`, so every replica and every rollback runs the same build. The Helm chart pins its `appVersion` unless you set `image.tag`.

## Authentication and the admin key

- [ ] **Anonymous access is off.** `AETHER_SECURITY_ALLOW_ANONYMOUS` must be unset or `false`; the Compose stack sets it to `true` for the demo. With it off, requests without a valid key get `401` ([authentication](security.md#authentication)).
- [ ] **Set a strong `AETHER_ADMIN_API_KEY`** (for example `openssl rand -hex 32`) and replace every `dev-admin-key-do-not-use-in-production` default in Compose and `k8s/05-secret.yaml`. With the Helm chart, put it in a Secret and set `adminKey.existingSecret`.
- [ ] **Keep `/admin/**` off the public internet.** Expose only `/v1/*` (and `/mcp/*` if you use the [MCP gateway](agents.md#mcp-gateway)) through your ingress; reach the admin API from an internal network or a VPN. The chart's Ingress (`ingress.enabled`) exposes `/v1` only by default.
- [ ] **Set `AETHER_ADMIN_CONSOLE_ORIGIN`** to the console's real origin if you run the operator console; it is the only origin allowed CORS access to `/admin/**`.
- [ ] **Issue one API key per application or team**, with rate, concurrency and monthly token limits ([Admin API](admin-api.md)). Consider [IP allowlists](security.md#per-key-ip-allowlists), [spend anomaly alerts](security.md#spend-anomaly-alerts) and [PII redaction](security.md#pii-redaction) per key.
- [ ] **Remove any bootstrap key.** `AETHER_LITE_BOOTSTRAP_API_KEY` is a lite-mode convenience with no limits.

## TLS and the network edge

- [ ] **Terminate TLS in front of the gateway** (load balancer, ingress controller or reverse proxy). The gateway serves plain HTTP on `GATEWAY_PORT` (default `8080`).
- [ ] **Set `AETHER_SECURITY_TRUSTED_PROXIES`** to your proxies' addresses or CIDR blocks so per-IP limits and allowlists see the real client address from `X-Forwarded-For`. Leave it empty if nothing proxies the gateway.
- [ ] **Restrict network access.** With a CNI that enforces NetworkPolicy, set `networkPolicy.enabled` in the Helm chart and scope `networkPolicy.ingress.from` to your ingress controller. A model server in the cluster needs its own rule in `networkPolicy.egress.extra`.
- [ ] **Allow egress** from the gateway to your providers' HTTPS endpoints. Provider base URLs that resolve to private addresses are refused unless the host is in `AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS` (`security.allowedProviderHosts` in the Helm chart); list only the [self-hosted models](providers.md#self-hosted-models-ollama-vllm-and-others) you run, as narrowly as you can.
- [ ] **Size `AETHER_MAX_REQUEST_BODY`** (default `16MB`) and your proxy's body limit for your largest attachments.
- [ ] **Allow long requests** in your proxy: streams and slow models can run for minutes. Set its idle and read timeouts above the gateway's own [request budget](routing.md#timeouts) (`AETHER_ROUTING_TIMEOUTS_REQUEST`, default ten minutes), so the gateway's `504 provider_timeout` reaches the client instead of the proxy's.

## Postgres and Redis

- [ ] **Use managed or properly operated Postgres with pgvector** (`GATEWAY_DB_URL`, `GATEWAY_DB_USER`, `GATEWAY_DB_PASSWORD`). `k8s/01-postgres.yaml` has no persistence, HA or backups. The Helm chart installs no database: set `postgres.host` and `postgres.existingSecret`.
- [ ] **Use a persistent, highly available Redis** (`SPRING_DATA_REDIS_HOST`, `SPRING_DATA_REDIS_PORT`). Quota checks fail closed when Redis is unreachable (`429 quota_store_unavailable`), so a Redis outage stops traffic. In the Helm chart: `redis.host`, and `redis.existingSecret` and `redis.tls` if your Redis uses a password or TLS.
- [ ] **Redis 5 or newer.** With an older one, every request of a key that has a concurrency limit is refused with `quota_store_unavailable`. The quota scripts have been run on Redis 5, 6.2, 7.2 and 8 and on Valkey 8; the tests in CI use Redis 8. All keys that one script touches share one Redis Cluster hash slot, so quotas also work on a cluster.
- [ ] **Set `maxmemory-policy noeviction` on that Redis**, and enough memory for the [exact-match cache](caching.md), which is in the same database. Several managed services default to `volatile-lru`, which does not protect quotas: every quota key has an expiry. If Redis evicts them, whether under `volatile-*` or `allkeys-*`, a key's or customer's budget starts again from zero in the middle of the month, taken concurrency slots stop counting, agent sessions forget their totals and budget alerts are sent twice. With `noeviction`, a full Redis refuses writes instead: requests of keys that have a limit or a budget get `429 quota_store_unavailable`, so alert on its memory.
- [ ] **Keep request-log partitions ahead.** `request_log` is partitioned by month with no default partition; the gateway keeps `AETHER_REQUEST_LOG_PARTITION_MONTHS_AHEAD` (default `6`) months created. Make sure the gateway runs at least once in that window so it can create more.
- [ ] **Alert on lost request-log rows.** The request log is best effort: if Postgres is away for long, rows are dropped and counted. Alert on `aether_gateway_request_log_dropped_total`, size `AETHER_REQUEST_LOG_QUEUE_CAPACITY` for the longest outage you want to ride out, and know [how to check the log against what was charged](observability.md#request-log-delivery).

## Secrets and provider credentials

- [ ] **Provider keys come from environment variables or stored credentials**, never from `routing.yaml`. In Kubernetes, put them in a Secret managed by your secrets tooling (External Secrets, Sealed Secrets, Vault), not the dev values in `k8s/05-secret.yaml`. The Helm chart loads them from `providerKeys.existingSecret`; don't use its inline `providerKeys.values`, `adminKey.value` or `postgres.password`, which end up in the release history.
- [ ] **Set `AETHER_ROUTING_FAIL_ON_MISSING_CREDENTIALS=true`** so a deployment whose Secret is missing a provider key fails to start instead of starting with that provider [passed over](providers.md#missing-credentials) on every request. The failed rollout leaves the previous pods serving. Leave it `false` only if you deliberately ship one `routing.yaml` to environments that hold different keys.
- [ ] **For [stored provider credentials](security.md#stored-provider-credentials)**, set the master key from a file or AWS KMS (`AETHER_CREDENTIALS_MASTER_KEY_SOURCE=file` or `aws-kms`) rather than a plain env var, and back it up: without it the stored credentials can't be decrypted.
- [ ] **Bedrock and Vertex use workload identity** where possible ([cloud credentials](security.md#cloud-credentials-for-bedrock-and-vertex)).

## Scaling and availability

- [ ] **Run at least two replicas** behind the Service, with the PodDisruptionBudget in `k8s/11-gateway-pdb.yaml`. The Helm chart defaults to three replicas and a PodDisruptionBudget, and takes `topologySpreadConstraints` to spread them across zones.
- [ ] **Keep the graceful-drain settings**: the readiness probe on `/actuator/health/readiness`, the `preStop` sleep and `terminationGracePeriodSeconds: 60`, so rolling updates don't cut in-flight streams. The 60 seconds are 10 for `preStop`, up to 30 to drain, up to 3 to give back the quota of requests that were cut (`AETHER_QUOTA_SHUTDOWN_WAIT`), up to 5 to write the request log (`AETHER_REQUEST_LOG_SHUTDOWN_WAIT`) and 12 to spare. Outside Kubernetes, give the process the same time: `docker stop` kills it after 10 seconds unless you set `--timeout` or, in Compose, `stop_grace_period`, as the shipped Compose files do. The Helm chart sets all three ([Kubernetes deployment](../design/kubernetes-deployment.md#the-graceful-drain-chain)).
- [ ] **Know what a killed pod leaves behind.** The concurrency slots and customer-budget holds of its requests free themselves within `AETHER_QUOTA_LEASE` (five minutes), however busy the key is; the token estimates of those requests stay counted for the month ([details](api.md#requests-that-end-early)). If your keys have tight concurrency limits, a shorter lease frees them sooner, but gives each round of renewals less time: a round has an eighth of the lease (at least a second), and what it does not get to waits for the next. One call renews up to 200 requests of one key, 128 calls run side by side. Measured with 8,000 streams on one replica: under 0.2 seconds with up to 800 keys, even 20 ms away from Redis; with 8,000 keys, 0.7 seconds at up to 5 ms and more than a second at 20 ms, so there use a lease of 30 seconds or longer.
- [ ] **During the upgrade from 1.6 or older**, old and new replicas count concurrency slots under different Redis keys. New replicas count both, old ones only their own, so while both run a key can have up to twice its concurrency limit in flight, never less than its limit because of the upgrade itself. Slots an old replica leaked go five minutes after the last request an old replica admitted. Token and customer budgets are shared without a gap.
- [ ] **Autoscale on in-flight streams, not CPU.** `k8s/12-gateway-hpa.yaml` (`autoscaling.enabled` in the Helm chart) scales on `aether_gateway_in_flight_streams` and needs Prometheus Adapter.
- [ ] **Know where the embedding model comes from.** Full-mode images after 1.6.0 carry it, so a pod needs no outbound access and no volume to start. An image up to 1.6.0 downloads about 530MB before it is ready unless the cache is on a volume (`modelCache.existingClaim` in the Helm chart). Running the jar without the image: see [the embedding model](#the-embedding-model).
- [ ] **Set memory limits with headroom** for native memory ([why](../design/kubernetes-deployment.md#memory-maxrampercentage-doesnt-see-native-memory)).
- [ ] **Set every route's chain to at least two providers** for the routes that matter, so a provider outage fails over instead of failing.
- [ ] **Set [timeouts](routing.md#timeouts) that match your models.** The defaults (`response` and `firstChunk` five minutes, `streamIdle` two, `request` ten) only stop a call that would hang for ever. Give interactive routes limits in seconds so a slow provider fails over while the user is still waiting ([Fast failover](routing.md#fast-failover)), and raise them for models that are slow by nature.

- [ ] **If your application embeds the starter, test its failover** before you rely on it: the TestKit runs your own routing file against [scripted outages](testkit-quickstart.md) (Experimental, new in 1.7.0). It does not check that production accepts your provider hosts.

## Observability

- [ ] **Scrape `/actuator/prometheus`** (`k8s/14-gateway-servicemonitor.yaml` or the chart's `serviceMonitor.enabled` for the Prometheus Operator) and import the Grafana dashboard ([Observability](observability.md)).
- [ ] **Alert on** error rate, circuit breaker state, latency, spend and quota refusals, and on `aether_gateway_provider_credentials_missing > 0`, `aether_gateway_provider_address_unverified > 0` and any increase of `aether_gateway_provider_auth_failures_total`, which is how you find an expired provider key while a fallback serves the traffic. A mistyped provider host [no longer stops the gateway from starting](providers.md#when-a-provider-host-does-not-resolve), so the address gauge is how you find one.
- [ ] **Alert on the semantic cache being off** if you rely on it: `aether_gateway_semantic_cache_state{state="unavailable"} == 1` or `{state="refused"} == 1`. The gateway keeps serving without the model, so nothing else will tell you.
- [ ] **Export traces** with the standard `OTEL_*` variables if you run an OpenTelemetry collector.
- [ ] **Configure [budget alerts](../configuration.md#budget-alerts)** and, if you need an audit trail outside the gateway, [audit export](observability.md#audit-export-to-object-storage-or-otlp).

## The embedding model

The semantic cache embeds prompts with one small model, `all-MiniLM-L6-v2`, run inside the gateway. It is two files, `model.onnx` (90 MB) and `tokenizer.json`. Each release pins them by SHA-256 in [`aether-gateway/embedding-model.lock`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/aether-gateway/embedding-model.lock), and the gateway loads only files that match ([ADR-040](../adr/040-bundled-pinned-embedding-model.md)). Lite mode has no semantic cache and no model.

**In the full-mode image** (after 1.6.0) the files are at `/opt/aether/embedding-model`, read-only, and `AETHER_CACHE_EMBEDDING_MODEL_DIR` points there. The gateway makes no network connection for the model, so it starts in an air-gapped cluster or behind an egress policy that allows only your providers. The model adds 91 MB to the image (628 MB to 719 MB uncompressed); the lite image is unchanged.

**Without the image** (the jar on a host, or your own image) the gateway looks in this order:

1. `AETHER_CACHE_EMBEDDING_MODEL_DIR`, when set. Only that directory is read and nothing is downloaded.
2. Otherwise `AETHER_CACHE_ONNX_RESOURCE_CACHE_DIR`, where an earlier start kept its download.
3. Otherwise it downloads the two files, from `AETHER_CACHE_EMBEDDING_MIRROR_URL` when set and from their pinned sources on GitHub when not, verifies them and keeps them in that directory.

To prepare the directory on a machine with network access, use the script next to the lock file, from a checkout of the release you run:

```bash
aether-gateway/fetch-embedding-model.sh /opt/aether/embedding-model
```

It downloads both files, retries transport failures, and exits with status 2 without keeping anything if a file does not match its checksum. Or copy the directory out of the image:

```bash
docker create --name aether-model ashishvaghelaa/aether-gateway-proxy:<version>
docker cp aether-model:/opt/aether/embedding-model ./embedding-model
docker rm aether-model
```

Copy the directory to the host, then start the gateway with `AETHER_CACHE_EMBEDDING_MODEL_DIR` set to it. When you copy files into a directory a running gateway is already retrying, copy to another name and rename. A file that is shorter than expected and changed within the last minute is taken for a copy in progress and tried again; one that has been left short is refused.

**A mirror.** If hosts can reach an internal artifact server but not GitHub, serve the two files from one base URL and set `AETHER_CACHE_EMBEDDING_MIRROR_URL=https://artifacts.example.com/aether/embedding-model`. The gateway requests `<url>/model.onnx` and `<url>/tokenizer.json`, and the checksums still apply. The same works when building the image behind a proxy (`docker build --build-arg EMBEDDING_MODEL_MIRROR=<url>`) and for the script (`EMBEDDING_MODEL_MIRROR=<url>`).

**When the model cannot be loaded** the gateway starts anyway. Routes with a semantic cache serve exact matches only, chat is unaffected and readiness stays `UP`. The gateway logs one warning with the cause, and retries in the background (after `AETHER_CACHE_SEMANTIC_RETRY_BACKOFF`, doubling up to 10 minutes) until the model loads; no restart is needed. The state is in `GET /actuator/health/semantic-cache` and in the `aether_gateway_semantic_cache_state` metric ([health checks](observability.md#health-checks)).

- Set `AETHER_CACHE_SEMANTIC_REQUIRED=true` if you would rather the gateway refused to start without the model.
- Set `AETHER_CACHE_SEMANTIC_ENABLED=false` if you do not use the semantic cache: the model is then neither loaded nor downloaded.

**A file that fails its checksum** is refused, logged at `ERROR`, and not retried: the state is `refused` until the file is replaced and the gateway restarted. Treat it as you would any artifact that is not what it claims to be, and find out where the file came from. See [troubleshooting](troubleshooting.md#the-semantic-cache-is-off).

The gateway also unpacks the tokenizer's native library from its own jar at startup, into `DJL_CACHE_DIR` if set, else `~/.djl.ai`, else the temporary directory. That needs a writable directory (the Helm chart mounts one) but no network.

## Backups

- [ ] **Back up Postgres**: it holds API keys, prompts and their versions, stored provider credentials (encrypted), the request log and the semantic cache. The cache can be rebuilt; the rest can't.
- [ ] **Keep `routing.yaml`, `cost-model.yaml` and `policies.yaml` in version control.** They hold no secrets.
- [ ] **Back up the credentials master key** separately from the database.
- [ ] **Redis** holds quota counters, rate limits and breaker hints; losing it resets current usage counters but no configuration.

## Upgrades and migrations

- [ ] **Read the release notes** for each version you skip.
- [ ] **Migrations run automatically.** Flyway applies new database migrations when the gateway starts, so there is no manual schema step. Back up Postgres first.
- [ ] **Roll out one version at a time** with a rolling update; keep the previous image tag ready for rollback.
- [ ] **Reload instead of restarting** for routing changes: `POST /admin/routes/reload` validates the new file and keeps the old policy if it is invalid. Environment changes (new provider keys) need a restart. `helm upgrade` rolls the pods on a routing change unless `rollOnConfigChange` is `false`.

### Rolling back to 1.6.0

1.7.0 adds no database migration and does not change the lite-mode SQLite schema, so 1.6.0 reads the same tables and no restore is needed. In full mode:

- **Redis stays as it is.** 1.6.0 runs with the keys 1.7.0 added present. Token and customer budgets are shared between the two versions.
- **Concurrency limits are looser during the rollback.** 1.6.0 does not see the slots 1.7.0 gateways hold, so while both versions run a key can have up to twice its concurrency limit in flight.
- **Put back the configuration you ran with 1.6.0.** Settings that are new in 1.7.0 do not work there. For example, 1.6.0 does not fill in `${...}` placeholders in `routing.yaml`, and it ignores `AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS`, so it refuses a provider on a private address.
- **The 1.6.0 image downloads the embedding model** (about 530MB) when it starts, unless the model is already on a volume. Allow the time and the network access.

Request-log rows that 1.7.0 wrote keep their meaning: `attempt_count` in them counts every call that reached a provider ([counts](routing.md#counts-before-and-after-160)).
