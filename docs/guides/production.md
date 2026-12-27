---
title: Production checklist
description: "What to change before exposing the gateway: auth and the admin key, TLS, Postgres and Redis, secrets, replicas, observability, backups and upgrades."
---

Work through this list before real traffic reaches the gateway. The shipped Compose file and `k8s/` manifests are demo and proof-test setups; each item says what to change. Items that name a Helm value refer to the [chart](deploying.md#helm-chart), whose defaults already cover the security context, probes and graceful drain. How to deploy is in [Deploying](deploying.md).

## Mode

- [ ] **Run full mode** (the default image tag, not `:lite`; `mode: full` in the Helm chart) for more than one replica, the semantic cache, or state you can't lose. Lite mode enforces limits per process, and without `AETHER_LITE_DATA_DIR` it forgets keys, prompts, the request log and budgets on restart ([Lite mode](../design/lite-mode.md)).
- [ ] **Pin an exact image version** (`ashishvaghelaa/aether-gateway-proxy:1.6.0`), not `latest` or `edge`, so every replica and every rollback runs the same build. The Helm chart pins its `appVersion` unless you set `image.tag`.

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
- [ ] **Keep request-log partitions ahead.** `request_log` is partitioned by month with no default partition; the gateway keeps `AETHER_REQUEST_LOG_PARTITION_MONTHS_AHEAD` (default `6`) months created. Make sure the gateway runs at least once in that window so it can create more.

## Secrets and provider credentials

- [ ] **Provider keys come from environment variables or stored credentials**, never from `routing.yaml`. In Kubernetes, put them in a Secret managed by your secrets tooling (External Secrets, Sealed Secrets, Vault), not the dev values in `k8s/05-secret.yaml`. The Helm chart loads them from `providerKeys.existingSecret`; don't use its inline `providerKeys.values`, `adminKey.value` or `postgres.password`, which end up in the release history.
- [ ] **Set `AETHER_ROUTING_FAIL_ON_MISSING_CREDENTIALS=true`** so a deployment whose Secret is missing a provider key fails to start instead of starting with that provider [passed over](providers.md#missing-credentials) on every request. The failed rollout leaves the previous pods serving. Leave it `false` only if you deliberately ship one `routing.yaml` to environments that hold different keys.
- [ ] **For [stored provider credentials](security.md#stored-provider-credentials)**, set the master key from a file or AWS KMS (`AETHER_CREDENTIALS_MASTER_KEY_SOURCE=file` or `aws-kms`) rather than a plain env var, and back it up: without it the stored credentials can't be decrypted.
- [ ] **Bedrock and Vertex use workload identity** where possible ([cloud credentials](security.md#cloud-credentials-for-bedrock-and-vertex)).

## Scaling and availability

- [ ] **Run at least two replicas** behind the Service, with the PodDisruptionBudget in `k8s/11-gateway-pdb.yaml`. The Helm chart defaults to three replicas and a PodDisruptionBudget, and takes `topologySpreadConstraints` to spread them across zones.
- [ ] **Keep the graceful-drain settings**: the readiness probe on `/actuator/health/readiness`, the `preStop` sleep and `terminationGracePeriodSeconds: 50`, so rolling updates don't cut in-flight streams. The Helm chart sets all three ([Kubernetes deployment](../design/kubernetes-deployment.md#the-graceful-drain-chain)).
- [ ] **Autoscale on in-flight streams, not CPU.** `k8s/12-gateway-hpa.yaml` (`autoscaling.enabled` in the Helm chart) scales on `aether_gateway_in_flight_streams` and needs Prometheus Adapter.
- [ ] **Give the embedding model cache a volume.** In full mode every new pod downloads about 530MB before it is ready unless the cache is on a volume: `modelCache.existingClaim` in the Helm chart (ReadWriteMany to share it across nodes).
- [ ] **Set memory limits with headroom** for native memory ([why](../design/kubernetes-deployment.md#memory-maxrampercentage-doesnt-see-native-memory)).
- [ ] **Set every route's chain to at least two providers** for the routes that matter, so a provider outage fails over instead of failing.
- [ ] **Set [timeouts](routing.md#timeouts) that match your models.** The defaults (`response` and `firstChunk` five minutes, `streamIdle` two, `request` ten) only stop a call that would hang for ever. Give interactive routes limits in seconds so a slow provider fails over while the user is still waiting ([Fast failover](routing.md#fast-failover)), and raise them for models that are slow by nature.

## Observability

- [ ] **Scrape `/actuator/prometheus`** (`k8s/14-gateway-servicemonitor.yaml` or the chart's `serviceMonitor.enabled` for the Prometheus Operator) and import the Grafana dashboard ([Observability](observability.md)).
- [ ] **Alert on** error rate, circuit breaker state, latency, spend and quota refusals, and on `aether_gateway_provider_credentials_missing > 0` and `aether_gateway_provider_address_unverified > 0`. A mistyped provider host [no longer stops the gateway from starting](providers.md#when-a-provider-host-does-not-resolve), so the second gauge is how you find one.
- [ ] **Export traces** with the standard `OTEL_*` variables if you run an OpenTelemetry collector.
- [ ] **Configure [budget alerts](../configuration.md#budget-alerts)** and, if you need an audit trail outside the gateway, [audit export](observability.md#audit-export-to-object-storage-or-otlp).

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
