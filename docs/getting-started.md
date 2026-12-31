---
title: Getting Started
description: "A first request through Aether Gateway in five minutes with Docker only: run one container, call the built-in echo model, then add a real provider."
sidebar:
  order: 2
---

Five minutes from nothing to a request through the gateway. All you need is Docker.

## 1. Run the gateway

Lite mode is the whole gateway in one container, with no Postgres, Redis or model download:

```bash
docker run -p 8080:8080 \
  -e AETHER_LITE_BOOTSTRAP_API_KEY=aeth_try_me \
  ashishvaghelaa/aether-gateway-proxy:lite
```

`:lite` is published with each release (`:edge-lite` tracks trunk). From a checkout, `make lite` (or `docker compose -f docker-compose.lite.yml up --build`) does the same, with the same key and data kept in a volume.

## 2. Send your first request

The bundled routing policy has an `echo` model that answers in-process, so no provider key is needed:

```bash
curl -sS -D - http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer aeth_try_me" -H "Content-Type: application/json" \
  -d '{"model":"echo","messages":[{"role":"user","content":"hello"}]}'
```

The reply is `Echo: hello` with `X-Aether-Cache: MISS`. Send it again and you get `X-Aether-Cache: EXACT_HIT`. Every response carries `X-Aether-*` headers saying what happened; see [response headers](/docs/guides/api/#response-headers).

Any OpenAI-compatible SDK works the same way: set its base URL to `http://localhost:8080/v1` and its API key to `aeth_try_me`. [`aether setup <client>`](/docs/cli/#setup) configures Claude Code, the OpenAI SDKs, Codex CLI and Aider for you.

## 3. Add a real provider

The image bundles a routing policy whose `gpt`, `gemini` and `claude` aliases route to OpenAI, Gemini and Anthropic once their key is set. The quickest real request is a restart with one key:

```bash
docker run -p 8080:8080 \
  -e AETHER_LITE_BOOTSTRAP_API_KEY=aeth_try_me \
  -e OPENAI_API_KEY=sk-... \
  ashishvaghelaa/aether-gateway-proxy:lite
```

Then send the step 2 request with `"model":"gpt"`. `GEMINI_API_KEY` (model `gemini`) and `ANTHROPIC_API_KEY` (model `claude`) work the same way. Without the key, the answer is `401 provider_credentials_missing`; with a wrong one, `502 no_healthy_provider`, and the gateway log says that the provider refused it.

### Your own providers and routes

To add providers or routes, run with your own `routing.yaml` mounted over the bundled one at `/app/config/routing.yaml` (the image sets `ROUTING_CONFIG_PATH` to that path). Start from the bundled file, [`routing.lite.yaml`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/aether-gateway/routing.lite.yaml):

```bash
curl -sSLo routing.yaml https://raw.githubusercontent.com/Ashish-CodeJourney/aether-gateway/trunk/aether-gateway/routing.lite.yaml
```

Add a provider under `providers:` and a route that uses it under `routes:`:

```yaml
providers:
  # ...the bundled entries stay as they are...
  groq-main:
    baseUrl: https://api.groq.com/openai/v1
    type: groq                    # or: ollama, gemini, openai-compatible, ...
    apiKeyEnvVar: GROQ_API_KEY    # the *name* of an env var, never the key itself

routes:
  # ...
  - alias: fast
    chain:
      - provider: groq-main
        model: llama-3.3-70b-versatile
```

`routing.yaml` never holds a secret, so it is safe to commit. Run the gateway with the file mounted, the provider's key, and an admin key you choose:

```bash
docker run -p 8080:8080 \
  -e AETHER_LITE_BOOTSTRAP_API_KEY=aeth_try_me \
  -e AETHER_ADMIN_API_KEY=my-admin-key \
  -e GROQ_API_KEY=gsk_... \
  -v "$PWD/routing.yaml:/app/config/routing.yaml:ro" \
  ashishvaghelaa/aether-gateway-proxy:lite
```

Set `AETHER_ADMIN_API_KEY` yourself to keep one key across restarts. Without it, lite mode generates an admin key for that run only and prints it once at startup, on the `AETHER ADMIN KEY: ...` line, which is written straight to stdout and is not scrubbed, so you can copy it from the container logs.

`"model":"fast"` now goes to Groq. After editing `routing.yaml`, reload it without a restart:

```bash
curl -sS -w '%{http_code}\n' -X POST http://localhost:8080/admin/routes/reload \
  -H "X-Aether-Admin-Key: my-admin-key"
# 200
```

- **Edit the file in place.** A single-file bind mount follows the file's inode; an editor that saves by writing a new file and renaming it leaves the container reading the old one. If that happens, restart the container.
- **A rejected reload changes nothing.** A base URL that resolves to a private or loopback address (`localhost`, `10.x`, `192.168.x`, Docker network names) is refused with `400` and a message naming the provider; the previous policy keeps serving.
- **A local Ollama or vLLM needs its host allow-listed.** Add `-e AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS=host.docker.internal` (or whichever host your `baseUrl` uses) to the `docker run` above; see [self-hosted models](guides/providers.md#self-hosted-models-ollama-vllm-and-others).
- A new environment variable (a provider key) needs a container restart; a `routing.yaml` change only needs the reload.

Every provider type is in [Providers](guides/providers.md); Bedrock and Vertex use [cloud credentials](guides/security.md#cloud-credentials-for-bedrock-and-vertex). If something fails, see [Troubleshooting](guides/troubleshooting.md).

## Lite mode limits

Lite mode is for evaluation and small single-replica deployments:

- **Not durable:** keys, prompts, the request log and budgets live in memory and reset on restart.
- **One replica only:** limits apply per process.
- **Exact-match cache only:** no semantic cache.

The full support matrix is in [Lite mode](/docs/design/lite-mode).

## The full stack

For the semantic cache, durable state, several replicas and Grafana, run from the repository root:

```bash
docker compose up -d
curl http://localhost:8080/actuator/health   # {"status":"UP", ...} after ~30s
```

| Service | Port | Purpose |
|---|---|---|
| Gateway | `8080` | `/v1/*` (client API) and `/admin/*` (control plane) |
| mock-primary, mock-fallback | `8082`, `8083` | Mock providers, so failover is demonstrable |
| Postgres + pgvector | `5433` | Semantic cache, request log, prompt registry |
| Redis | `6379` | Quotas, rate limits, circuit breaker hints |
| Prometheus | `9090` | Metrics |
| Grafana | `3000` | Dashboard: cost, hit rate, breaker state, savings |

The Compose stack sets `AETHER_SECURITY_ALLOW_ANONYMOUS=true`, so requests without a key are served (unmetered, rate-limited per IP). That is a local-demo setting; elsewhere a request without a valid key gets `401` ([authentication](/docs/guides/security/#authentication)). The admin key defaults to `dev-admin-key-do-not-use-in-production`; change it before exposing the stack. `/healthz` answers a plain `ok` ([health checks](/docs/guides/observability/#health-checks)).

The operator console (API keys, prompts, cache stats, request log) runs with `cd console && npm install && npm run dev` on `http://localhost:5173`; see [`console/README.md`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/console/README.md).

## Next steps

- [API](/docs/guides/api/): streaming, tools, images, structured output, the Messages and Responses APIs, batches.
- [Routing](/docs/guides/routing/): failover chains, [tiered routing](/docs/guides/routing/#cost-aware-tiered-routing), [A/B splits](/docs/guides/routing/#ab-traffic-split-between-routes).
- [Security](/docs/guides/security/): API keys, [policy rules](/docs/guides/security/#policy-rules), PII redaction.
- [Agents](/docs/guides/agents/): sessions, run budgets and the [MCP gateway](/docs/guides/agents/#mcp-gateway).
- [Prompts](/docs/guides/prompts/): the registry and [prompt evaluation](/docs/guides/prompts/#evaluating-a-prompt-version-before-promoting-it).
- [Configuration reference](/docs/configuration): every environment variable, with its default.
- Spring Boot application? [Test its failover](guides/testkit-quickstart.md) with no provider key (the TestKit, Experimental, new in 1.7.0).
