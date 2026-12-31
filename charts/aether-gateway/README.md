# aether-gateway Helm chart

Installs [Aether Gateway](https://ashish-codejourney.github.io/aether-gateway/) on Kubernetes: a Deployment and Service with the probes, graceful drain and security context of the manifests in [`k8s/`](../../k8s), a ConfigMap for the routing policy and cost model, and optional Ingress, ServiceMonitor, NetworkPolicy, HorizontalPodAutoscaler and PodDisruptionBudget.

The chart installs the gateway only. It does not install Postgres or Redis.

- Chart version `0.1.0`, gateway version (`appVersion`) `1.6.0`
- Kubernetes 1.25 or newer
- Helm 3 or Helm 4 (CI checks the chart with 3.19 and 4.3)

The chart is not published to a chart repository yet. Install it from a checkout of this repository.

## Install

### Lite mode: one pod, nothing else

Lite mode needs no Postgres and no Redis. It runs exactly one replica.

```bash
git clone https://github.com/Ashish-CodeJourney/aether-gateway.git && cd aether-gateway

kubectl create namespace aether-gateway
kubectl -n aether-gateway create secret generic aether-lite \
  --from-literal=AETHER_ADMIN_API_KEY="$(openssl rand -hex 32)" \
  --from-literal=AETHER_LITE_BOOTSTRAP_API_KEY="aeth_$(openssl rand -hex 16)"

helm install aether charts/aether-gateway -n aether-gateway \
  --set mode=lite \
  --set lite.persistence.enabled=true \
  --set adminKey.existingSecret=aether-lite \
  --set lite.bootstrapApiKey.existingSecret=aether-lite
```

Check it:

```bash
kubectl -n aether-gateway rollout status deploy/aether-aether-gateway
kubectl -n aether-gateway port-forward svc/aether-aether-gateway 8080:8080 &

KEY=$(kubectl -n aether-gateway get secret aether-lite -o jsonpath='{.data.AETHER_LITE_BOOTSTRAP_API_KEY}' | base64 -d)
curl -sS http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -d '{"model":"echo","messages":[{"role":"user","content":"hello"}]}'
# ... "content":"Echo: hello" ...
```

`lite.persistence.enabled=true` keeps API keys, prompts, the request log, budgets and the exact-match cache in one SQLite file on a PersistentVolumeClaim. Without it, they are lost when the pod restarts. What lite mode does and does not support: [Lite mode](https://ashish-codejourney.github.io/aether-gateway/docs/design/lite-mode).

### Full mode: Postgres and Redis

Full mode needs Postgres with the [pgvector](https://github.com/pgvector/pgvector) extension, and Redis 5 or newer. Create the Secrets first (or have External Secrets, Sealed Secrets or Vault create them), then point the chart at them:

```bash
kubectl create namespace aether-gateway
kubectl -n aether-gateway create secret generic aether-admin \
  --from-literal=AETHER_ADMIN_API_KEY="$(openssl rand -hex 32)"
kubectl -n aether-gateway create secret generic aether-postgres \
  --from-literal=GATEWAY_DB_PASSWORD='...'
kubectl -n aether-gateway create secret generic aether-provider-keys \
  --from-literal=OPENAI_API_KEY='sk-...' --from-literal=GEMINI_API_KEY='...'
```

```yaml
# my-values.yaml
postgres:
  host: my-postgres.example.internal
  database: aether
  username: aether
  existingSecret: aether-postgres

redis:
  host: my-redis.example.internal

adminKey:
  existingSecret: aether-admin

providerKeys:
  existingSecret: aether-provider-keys

routing:
  config:
    providers:
      openai:
        baseUrl: https://api.openai.com/v1
        type: openai
        apiKeyEnvVar: OPENAI_API_KEY
      gemini-main:
        baseUrl: https://generativelanguage.googleapis.com
        type: gemini
        apiKeyEnvVar: GEMINI_API_KEY
    routes:
      - alias: gpt
        chain:
          - provider: openai
            model: gpt-4o-mini
          - provider: gemini-main
            model: gemini-flash-latest
        cache:
          enabled: true
          semantic: false
          ttl: 6h
```

```bash
helm install aether charts/aether-gateway -n aether-gateway -f my-values.yaml
```

Anonymous access is off, so create an API key through the [admin API](https://ashish-codejourney.github.io/aether-gateway/docs/guides/admin-api) before sending requests. Go through the [production checklist](https://ashish-codejourney.github.io/aether-gateway/docs/guides/production) before real traffic.

For a throwaway cluster, `kubectl apply -f k8s/00-namespace.yaml -f k8s/01-postgres.yaml -f k8s/02-redis.yaml` starts a Postgres and a Redis with no persistence. The chart's default `postgres.host` and `redis.host` match their Service names, so `helm install aether charts/aether-gateway -n aether-gateway` connects to them.

### Upgrade and uninstall

```bash
helm upgrade aether charts/aether-gateway -n aether-gateway -f my-values.yaml
helm test aether -n aether-gateway        # GET /healthz through the Service
helm uninstall aether -n aether-gateway
```

Database migrations run when the gateway starts, so an upgrade needs no manual schema step. Back up Postgres first. `helm uninstall` deletes the lite-mode PersistentVolumeClaim with the release; add `helm.sh/resource-policy: keep` to `lite.persistence.annotations` to keep it.

## Secrets

By default the chart renders no Secret. Each credential is read from a Secret you name:

| Credential | Values | Environment variable |
|---|---|---|
| Admin key | `adminKey.existingSecret`, `adminKey.key` | `AETHER_ADMIN_API_KEY` |
| Postgres password (and optionally user and URL) | `postgres.existingSecret`, `postgres.passwordKey`, `postgres.usernameKey`, `postgres.urlKey` | `GATEWAY_DB_PASSWORD`, `GATEWAY_DB_USER`, `GATEWAY_DB_URL` |
| Redis password | `redis.existingSecret`, `redis.passwordKey` | `SPRING_DATA_REDIS_PASSWORD` |
| Provider API keys | `providerKeys.existingSecret` | Every key of the Secret, loaded with `envFrom` |
| Lite bootstrap API key | `lite.bootstrapApiKey.existingSecret`, `lite.bootstrapApiKey.key` | `AETHER_LITE_BOOTSTRAP_API_KEY` |

Name the keys of the provider Secret after each provider's `apiKeyEnvVar` in the routing policy. The routing policy holds the variable's name, never the key.

For a throwaway install you can pass a value inline instead (`adminKey.value`, `postgres.password`, `redis.password`, `providerKeys.values`, `lite.bootstrapApiKey.value`). Only then does the chart render a Secret, and the value ends up in your Helm release history. An `existingSecret` wins over an inline value.

The gateway reads credentials at startup. After changing an existing Secret, restart the pods: `kubectl -n aether-gateway rollout restart deploy/aether-aether-gateway`.

## Routing policy and cost model

`routing.config`, `costModel.config` and `policies.config` take the file's content as a YAML map or as a string, and are rendered into one ConfigMap mounted at `/config`.

- `routing.config` unset: [`files/routing.yaml`](files/routing.yaml), one `echo` route answered in-process.
- `costModel.config` unset: [`files/cost-model.yaml`](files/cost-model.yaml), a copy of [`aether-gateway/cost-model.yaml`](../../aether-gateway/cost-model.yaml). A test fails the build when the two differ.
- `policies.config` unset: no policy rules.

`routing.config` may use [`${NAME}` placeholders](https://ashish-codejourney.github.io/aether-gateway/docs/guides/routing/#placeholders-in-routingyaml), which the gateway resolves from its environment: set the variables with `extraEnv`. Helm leaves `${...}` alone. A placeholder cannot expand a credential; provider keys go in `secrets`.

`helm upgrade` with a changed policy rolls the pods, because the pod template carries a checksum of the ConfigMap. The gateway can also reload without a restart: set `rollOnConfigChange: false`, upgrade, wait for the kubelet to refresh the mounted files (a minute or two), then call `POST /admin/routes/reload` (and `/admin/cost-model/reload`, `/admin/policies/reload`) on each pod. An invalid file is refused and the previous one stays in force.

To manage the ConfigMap yourself, set `existingConfigMap` to its name. It needs the keys `routing.yaml` and `cost-model.yaml`, and may have `policies.yaml`.

## Self-hosted models in the cluster

The gateway refuses a provider `baseUrl` that resolves to a private address, which includes every Kubernetes Service. To route to a model server you run in the cluster (Ollama, vLLM), list its host in `security.allowedProviderHosts`:

```yaml
security:
  allowedProviderHosts:
    - ollama

routing:
  config:
    providers:
      ollama:
        baseUrl: http://ollama:11434
        type: ollama
    routes:
      - alias: local
        chain:
          - provider: ollama
            model: llama3.2
```

- An entry is a host name, an IP address or a CIDR range, with no scheme or port. A host name must be spelled as in `baseUrl`: `ollama` does not allow `ollama.models.svc.cluster.local`.
- The list is rendered as `AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS` and read at startup, so a change rolls the pods.
- The setting was added after gateway 1.6.0, which ignores it. Until the next release, set `image.tag` to `edge` (`edge-lite` in lite mode).
- With `networkPolicy.enabled`, add an egress rule for the model server (below).

vLLM and other OpenAI-compatible servers work the same way with `type: openai-compatible` and a `baseUrl` such as `http://vllm:8000/v1`. The entry forms and their limits: [self-hosted models](https://ashish-codejourney.github.io/aether-gateway/docs/guides/providers/#self-hosted-models-ollama-vllm-and-others).

## Values

### Mode, image and scale

| Value | Default | Description |
|---|---|---|
| `mode` | `full` | `full` (Postgres + Redis, many replicas) or `lite` (one pod, no external services) |
| `image.repository` | `ashishvaghelaa/aether-gateway-proxy` | Image repository |
| `image.tag` | `""` | Empty: the chart's `appVersion` (`1.6.0`), with a `-lite` suffix in lite mode |
| `image.pullPolicy` | `IfNotPresent` | Image pull policy |
| `imagePullSecrets` | `[]` | Pull secrets for a private registry |
| `nameOverride`, `fullnameOverride` | `""` | Override the generated resource names |
| `replicaCount` | `3` | Replicas in full mode. Ignored when `autoscaling.enabled`. Lite mode always runs one |
| `strategy` | RollingUpdate, `maxUnavailable: 1`, `maxSurge: 1` | Deployment strategy in full mode. Lite mode always uses `Recreate` |
| `resources` | requests `500m` / `1.5Gi`, limit `3Gi` memory | Sized for full mode, where the embedding model needs native memory beyond the JVM heap. Lite mode runs in a `1Gi` limit |

### Postgres and Redis (full mode)

| Value | Default | Description |
|---|---|---|
| `postgres.host` | `postgres` | Postgres host. Needs the pgvector extension |
| `postgres.port` | `5432` | Postgres port |
| `postgres.database` | `aether` | Database name |
| `postgres.url` | `""` | Full JDBC URL; overrides host, port and database |
| `postgres.username` | `postgres` | Database user |
| `postgres.existingSecret` | `""` | Secret with the database password |
| `postgres.passwordKey` | `GATEWAY_DB_PASSWORD` | Key of the password in the Secret |
| `postgres.usernameKey` | `""` | Key of the user in the Secret; overrides `postgres.username` |
| `postgres.urlKey` | `""` | Key of a JDBC URL in the Secret; overrides `postgres.url` and host, port, database |
| `postgres.password` | `""` | Inline password, rendered into a release-owned Secret. Prefer `existingSecret` |
| `redis.host` | `redis` | Redis host |
| `redis.port` | `6379` | Redis port |
| `redis.tls` | `false` | Connect to Redis with TLS |
| `redis.username` | `""` | Redis ACL user |
| `redis.existingSecret` | `""` | Secret with the Redis password |
| `redis.passwordKey` | `SPRING_DATA_REDIS_PASSWORD` | Key of the password in the Secret |
| `redis.password` | `""` | Inline password, rendered into a release-owned Secret. Prefer `existingSecret` |
| `modelCache.existingClaim` | `""` | PersistentVolumeClaim mounted at `/onnx-cache`. Needed only where the gateway downloads the embedding model itself (an image up to 1.6.0, or `AETHER_CACHE_EMBEDDING_MODEL_DIR` set to empty): it keeps the download across rescheduling. Images after 1.6.0 carry the model and download nothing |
| `modelCache.emptyDir` | `{}` | Used when no claim is set |

### Keys

| Value | Default | Description |
|---|---|---|
| `adminKey.existingSecret` | `""` | Secret with the admin key. Without an admin key, full mode rejects every `/admin/**` request and lite mode generates a key on each start |
| `adminKey.key` | `AETHER_ADMIN_API_KEY` | Key of the admin key in the Secret |
| `adminKey.value` | `""` | Inline admin key, rendered into a release-owned Secret. Prefer `existingSecret` |
| `providerKeys.existingSecret` | `""` | Secret whose keys all become environment variables (`OPENAI_API_KEY`, ...) |
| `providerKeys.values` | `{}` | Inline provider keys, rendered into a release-owned Secret. Prefer `existingSecret` |

### Lite mode

| Value | Default | Description |
|---|---|---|
| `lite.persistence.enabled` | `false` | Keep state in a SQLite file on a volume (`AETHER_LITE_DATA_DIR`) |
| `lite.persistence.existingClaim` | `""` | Use this PersistentVolumeClaim instead of creating one |
| `lite.persistence.storageClass` | `""` | Storage class; empty uses the cluster default |
| `lite.persistence.accessModes` | `[ReadWriteOnce]` | Access modes of the claim |
| `lite.persistence.size` | `1Gi` | Size of the claim |
| `lite.persistence.annotations` | `{}` | Annotations of the claim |
| `lite.persistence.mountPath` | `/data` | Where the volume is mounted |
| `lite.bootstrapApiKey.existingSecret` | `""` | Secret with a gateway API key registered at startup, with no limits |
| `lite.bootstrapApiKey.key` | `AETHER_LITE_BOOTSTRAP_API_KEY` | Key of the bootstrap key in the Secret |
| `lite.bootstrapApiKey.value` | `""` | Inline bootstrap key. Prefer `existingSecret` |

### Configuration

| Value | Default | Description |
|---|---|---|
| `routing.config` | unset | `routing.yaml` as a map or a string. Unset: `files/routing.yaml` |
| `costModel.config` | unset | `cost-model.yaml` as a map or a string. Unset: `files/cost-model.yaml` |
| `policies.config` | unset | `policies.yaml` as a map or a string. Unset: no rules |
| `existingConfigMap` | `""` | Use this ConfigMap instead of rendering one |
| `rollOnConfigChange` | `true` | Roll the pods when the rendered ConfigMap changes |
| `security.allowedProviderHosts` | `[]` | Hosts, IP addresses or CIDR ranges a provider `baseUrl` may use although they are private, e.g. an in-cluster Ollama Service. Rendered comma-joined as `AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS`, only when not empty. Needs a gateway newer than 1.6.0 |
| `extraEnv` | `[]` | Extra environment variables, for any [setting](https://ashish-codejourney.github.io/aether-gateway/docs/configuration) |
| `extraEnvFrom` | `[]` | Extra `envFrom` sources |
| `extraVolumes`, `extraVolumeMounts` | `[]` | Extra volumes and mounts, e.g. a credentials master key file |

### Network

| Value | Default | Description |
|---|---|---|
| `service.type` | `ClusterIP` | Service type |
| `service.port` | `8080` | Service port |
| `service.annotations` | `{}` | Service annotations |
| `containerPort` | `8080` | Port the gateway listens on (`GATEWAY_PORT`) |
| `ingress.enabled` | `false` | Render an Ingress |
| `ingress.className` | `""` | Ingress class |
| `ingress.annotations` | `{}` | Ingress annotations. Streams need buffering off and a long read timeout |
| `ingress.hosts` | `aether.example.com`, path `/v1` | Hosts and paths. Expose `/v1` (and `/mcp` if you use it), not `/admin` or `/actuator` |
| `ingress.tls` | `[]` | TLS hosts and secrets |
| `networkPolicy.enabled` | `false` | Render a NetworkPolicy. Needs a CNI that enforces it |
| `networkPolicy.ingress.from` | `[]` | Peers allowed to reach the gateway port. Empty: any source |
| `networkPolicy.egress.enabled` | `true` | Restrict egress too: DNS, Postgres, Redis and the provider ports |
| `networkPolicy.egress.postgres.to`, `networkPolicy.egress.redis.to` | `[]` | Peers for the Postgres and Redis ports. Empty: any destination on that port |
| `networkPolicy.egress.providers.to` | `[]` | Peers for provider APIs. Empty: any destination |
| `networkPolicy.egress.providers.ports` | `[443]` | Provider API ports |
| `networkPolicy.egress.extra` | `[]` | Extra egress rules, e.g. an OTLP collector or an in-cluster model server |

The egress rules cover DNS, Postgres, Redis and provider APIs on port 443. A model server in the cluster listens on another port, so it needs its own rule as well as an entry in `security.allowedProviderHosts`:

```yaml
networkPolicy:
  enabled: true
  egress:
    extra:
      - to:
          - podSelector:
              matchLabels:
                app: ollama
        ports:
          - port: 11434
            protocol: TCP
```

### Availability

| Value | Default | Description |
|---|---|---|
| `autoscaling.enabled` | `false` | Render a HorizontalPodAutoscaler (full mode). Needs Prometheus Adapter |
| `autoscaling.minReplicas`, `autoscaling.maxReplicas` | `3`, `10` | Replica bounds |
| `autoscaling.inFlightStreamsPerPod` | `50` | Target average of `aether_gateway_in_flight_streams` per pod |
| `autoscaling.metrics` | `[]` | Replace the in-flight-streams metric with your own |
| `autoscaling.behavior` | scale-down window `120s` | HPA behavior |
| `podDisruptionBudget.enabled` | `true` | Render a PodDisruptionBudget (full mode) |
| `podDisruptionBudget.minAvailable` | `""` | Set this or `maxUnavailable`, not both |
| `podDisruptionBudget.maxUnavailable` | `1` | Pods that may be down during a voluntary disruption |
| `terminationGracePeriodSeconds` | `60` | Must cover `preStopSleepSeconds` + the gateway's 30s shutdown phase + 3s to give back the quota of cut requests (`AETHER_QUOTA_SHUTDOWN_WAIT`) + 5s to write the request log (`AETHER_REQUEST_LOG_SHUTDOWN_WAIT`), with a margin |
| `preStopSleepSeconds` | `10` | Wait before SIGTERM, so the Service stops routing to the pod first |
| `startupProbe`, `readinessProbe`, `livenessProbe` | see `values.yaml` | Probes on `/actuator/health/readiness` and `/actuator/health/liveness`. The startup probe allows 5 minutes: images after 1.6.0 start in seconds, images up to 1.6.0 download the embedding model first |
| `topologySpreadConstraints`, `affinity`, `nodeSelector`, `tolerations`, `priorityClassName` | empty | Scheduling |

### Observability

| Value | Default | Description |
|---|---|---|
| `serviceMonitor.enabled` | `false` | Render a ServiceMonitor. Needs the Prometheus Operator CRDs |
| `serviceMonitor.interval` | `15s` | Scrape interval |
| `serviceMonitor.scrapeTimeout` | `""` | Scrape timeout |
| `serviceMonitor.path` | `/actuator/prometheus` | Metrics path |
| `serviceMonitor.labels` | `{}` | Extra labels, e.g. the `release` label your Prometheus selects on |

Without the Prometheus Operator, scrape `/actuator/prometheus` on the Service port. Traces use the standard `OTEL_*` variables through `extraEnv`.

### Security

| Value | Default | Description |
|---|---|---|
| `podSecurityContext` | non-root, uid/gid/fsGroup `999`, `RuntimeDefault` seccomp | Pod security context. `999` is the image's `aether` user |
| `securityContext` | no privilege escalation, read-only root filesystem, all capabilities dropped | Container security context. The chart mounts an emptyDir at `/tmp` |
| `serviceAccount.create` | `true` | Create a ServiceAccount |
| `serviceAccount.name` | `""` | Name of the ServiceAccount to use or create |
| `serviceAccount.annotations` | `{}` | e.g. a workload identity annotation for Bedrock or Vertex AI |
| `serviceAccount.automountServiceAccountToken` | `false` | The gateway does not call the Kubernetes API |
| `podAnnotations`, `podLabels` | `{}` | Extra pod annotations and labels |

## Checking the chart

```bash
.github/scripts/chart-validate.sh
```

runs `helm lint`, renders the chart with the default values and each file in [`ci/`](ci), validates the output with [kubeconform](https://github.com/yannh/kubeconform), and checks what was rendered. It needs `helm`, `kubeconform` and `yq` on your `PATH`. CI runs it with Helm 3 and Helm 4 on every change to `charts/` or `k8s/`, then installs the chart in lite mode on a kind cluster and sends a request through it.
