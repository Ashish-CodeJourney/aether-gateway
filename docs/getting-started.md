---
title: Getting Started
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

Restart the container with a provider key; the bundled `gpt`, `gemini` and `claude` aliases then route to the real provider:

```bash
docker run -p 8080:8080 \
  -e AETHER_LITE_BOOTSTRAP_API_KEY=aeth_try_me \
  -e OPENAI_API_KEY=sk-... \
  ashishvaghelaa/aether-gateway-proxy:lite
```

`GEMINI_API_KEY` and `ANTHROPIC_API_KEY` work the same way. To add your own provider, give it an entry in `routing.yaml` and reference it from a route's `chain:`:

```yaml
providers:
  groq-main:
    baseUrl: https://api.groq.com/openai/v1
    type: groq                    # or: ollama, gemini, openai-compatible, ...
    apiKeyEnvVar: GROQ_API_KEY    # the *name* of an env var, never the key itself
```

`routing.yaml` never holds a secret, so it is safe to commit. Set the named variable on the gateway and reload without a restart:

```bash
curl -X POST http://localhost:8080/admin/routes/reload -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY"
```

A base URL that resolves to a private address is rejected (`400`) and the previous policy keeps serving. Lite mode prints a generated admin key once at startup if you didn't set `AETHER_ADMIN_API_KEY`. Every provider type is in [Providers](/docs/guides/providers/); Bedrock and Vertex use [cloud credentials](/docs/guides/security/#cloud-credentials-for-bedrock-and-vertex).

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
curl http://localhost:8080/actuator/health   # {"status":"UP", ...} after ~30s (first run downloads a ~90MB embedding model)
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
