<p align="center">
  <img src="docs-site/public/logo.svg" alt="Aether Gateway" width="320">
</p>

# Aether Gateway

[![CI](https://github.com/Ashish-CodeJourney/aether-gateway/actions/workflows/ci.yml/badge.svg)](https://github.com/Ashish-CodeJourney/aether-gateway/actions/workflows/ci.yml)
[![Docs](https://github.com/Ashish-CodeJourney/aether-gateway/actions/workflows/docs.yml/badge.svg)](https://github.com/Ashish-CodeJourney/aether-gateway/actions/workflows/docs.yml)
[![Release](https://img.shields.io/github/v/release/Ashish-CodeJourney/aether-gateway)](https://github.com/Ashish-CodeJourney/aether-gateway/releases/latest)
[![Docs](https://img.shields.io/badge/docs-website-blue)](https://ashish-codejourney.github.io/aether-gateway/)
[![Docker](https://img.shields.io/badge/docker-ashishvaghelaa%2Faether--gateway--proxy-2496ED?logo=docker&logoColor=white)](https://hub.docker.com/r/ashishvaghelaa/aether-gateway-proxy)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

**The LLM gateway for Java teams.** Self-hosted, OpenAI-compatible and MIT licensed. Any language can call it over HTTP, and Spring Boot applications can also embed it with the starter.

One endpoint in front of all your LLM providers, speaking both the OpenAI and the Anthropic API, with failover, caching, quotas, PII redaction and per-request cost tracking built in. The server runs on Java 25 / Spring Boot 4.1; your applications don't have to. The Spring Boot starter runs inside your own application on Java 21 or newer.

<p align="center">
  <a href="https://ashish-codejourney.github.io/aether-gateway/#watch">
    <img src="docs-site/public/demo/aether-demo.gif" alt="Aether Gateway demo: a real Claude request with cost headers, the same request served from cache for $0, and automatic failover" width="820">
  </a>
  <br>
  <a href="https://ashish-codejourney.github.io/aether-gateway/#watch"><b>▶ Watch the 70-second demo</b></a>
</p>

**[Documentation](https://ashish-codejourney.github.io/aether-gateway/)**: setup guide, usage guide, [integration guides](https://ashish-codejourney.github.io/aether-gateway/docs/integrations/) for frameworks and agents, architecture decision records and design docs.

## Who it's for

- **Java and Spring Boot teams** first: a gateway you can read, debug, extend and run with tooling you already know, and embed in an application with the [Spring Boot starter](https://ashish-codejourney.github.io/aether-gateway/docs/spring-boot-starter/).
- Teams that want **one OpenAI-compatible endpoint** across Ollama, Groq, Gemini, Anthropic, OpenAI and any other OpenAI-compatible provider, without changing application code when a provider changes or goes down.
- Teams that need to **self-host** the gateway, keeping prompts, keys and the request log on their own infrastructure.

Not on the JVM? Nothing in your application changes: it calls the gateway over HTTP with the OpenAI or Anthropic SDK it already uses.

## Quickstart

### Try it in one container

Lite mode runs the whole gateway in a single container: no Postgres, no Redis, no model download.

```bash
docker run -p 8080:8080 -e AETHER_LITE_BOOTSTRAP_API_KEY=aeth_try_me ashishvaghelaa/aether-gateway-proxy:lite
# or, from a checkout: make lite   (same key, aeth_try_me)

curl -sS -D - http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer aeth_try_me" -H "Content-Type: application/json" \
  -d '{"model":"echo","messages":[{"role":"user","content":"hello"}]}'
# "Echo: hello" with X-Aether-Cache: MISS. Send it again: X-Aether-Cache: EXACT_HIT
```

Building the images from a checkout needs Docker BuildKit with the `buildx` plugin (bundled with Docker Desktop; on Linux install `docker-buildx-plugin`). The published images need neither.

The `echo` model answers in-process, so you need no provider key. Add `-e OPENAI_API_KEY=...` (or `GEMINI_API_KEY`, `ANTHROPIC_API_KEY`) and use the `gpt`, `gemini` or `claude` model aliases for real providers. To add your own providers, mount a `routing.yaml` over `/app/config/routing.yaml`; [Getting started](https://ashish-codejourney.github.io/aether-gateway/docs/getting-started/) walks through it.

Lite mode is single-replica and caching is exact-match only. By default it is **not durable**: API keys, prompts, the request log and budgets reset on restart. Set `AETHER_LITE_DATA_DIR` to a mounted volume (as `docker-compose.lite.yml` does) to persist them to an embedded SQLite file. See [lite mode](https://ashish-codejourney.github.io/aether-gateway/docs/design/lite-mode) for the full support matrix. `:lite` is published with each release; `:edge-lite` tracks trunk.

### Call it from your code

Any language can call the gateway over HTTP; the JVM is only what the server runs on. Point any OpenAI SDK at `http://localhost:8080/v1` with the demo key:

**Python**

```python
from openai import OpenAI

client = OpenAI(base_url="http://localhost:8080/v1", api_key="aeth_try_me")
reply = client.chat.completions.create(
    model="echo",
    messages=[{"role": "user", "content": "What is 2+2?"}],
)
print(reply.choices[0].message.content)
```

**TypeScript**

```ts
import OpenAI from "openai";

const client = new OpenAI({ baseURL: "http://localhost:8080/v1", apiKey: "aeth_try_me" });
const reply = await client.chat.completions.create({
  model: "echo",
  messages: [{ role: "user", content: "What is 2+2?" }],
});
console.log(reply.choices[0].message.content);
```

### The full stack (Docker Compose)

For the semantic cache, durable Postgres/Redis state, mock providers that demonstrate failover, and Grafana, run the Compose stack from a checkout:

```bash
docker compose up -d
# First run builds the images, which takes a few minutes; then:
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{"model":"mock","messages":[{"role":"user","content":"hello"}]}'
```

That brings up the gateway, Postgres + pgvector, Redis, two mock providers (so you can test failover without a real outage), Prometheus, and Grafana with a pre-built dashboard at `http://localhost:3000`. You don't need any provider keys to try it.

The Compose stack allows anonymous requests so the quickstart works without creating a key first. Outside local development, create real API keys through the admin API. Anonymous access is off by default and in the Kubernetes manifests. To use real providers, set their keys (for example `OPENAI_API_KEY` or `GEMINI_API_KEY`) in your shell or a root `.env` file and use the `gpt` or `gemini` model aliases from [`routing.docker.yaml`](routing.docker.yaml).

### What you get back

Every response includes headers that show what the gateway did. This output was captured from the Compose stack:

```console
$ curl -sS -D - http://localhost:8080/v1/chat/completions -H "Content-Type: application/json" \
    -d '{"model":"mock","messages":[{"role":"user","content":"What is 2+2?"}]}'
HTTP/1.1 200 OK
X-Aether-Cache: MISS
X-Aether-Cost-USD: 0.0000195
X-Aether-Attempts: 1
X-Aether-Provider: mock-primary

# Same prompt again: served from the exact-match cache, no provider call, no cost
X-Aether-Cache: EXACT_HIT
X-Aether-Cost-USD: 0
X-Aether-Attempts: 0

# Make the primary provider fail, then send a new prompt.
# The gateway tries the primary twice, then fails over. The client changes nothing.
$ curl -sS -X POST http://localhost:8082/_mock/config \
    -H "Content-Type: application/json" -d '{"fail_mode":"503","fail_rate":1.0}'
X-Aether-Cache: MISS
X-Aether-Attempts: 3
X-Aether-Failover-Chain: mock-primary,mock-fallback
X-Aether-Provider: mock-fallback
```

### The `aether` CLI

A command-line client for the admin API (see [docs/cli.md](docs/cli.md)):

```bash
cd aether-gateway && ./gradlew :gateway-cli:fatJar
export AETHER_URL=http://localhost:8080 AETHER_ADMIN_TOKEN=your-admin-key
alias aether="$PWD/gateway-cli/bin/aether"

KEY=$(aether keys create --name ci)
aether cost report --since 7d --group-by provider
aether tail --model gpt
aether receipt verify "$RECEIPT"   # check an X-Aether-Receipt header against the gateway's published keys
aether setup claude-code --key "$KEY" --dry-run   # optional: send Claude Code (or openai-sdk, codex, aider) traffic through the gateway
```

## Features

Not every feature is equally proven, so each one carries a maturity label:

- `Stable`: unit, integration and acceptance tests, exercised against the real dependency it talks to (real Postgres and Redis), or it needs none.
- `Beta`: complete and tested, but only against a stub or emulator of the service it talks to, or new in the December 2026 releases.
- `Experimental`: the newest work, or a measured accuracy limit; the API or behaviour may change.

[Feature status](https://ashish-codejourney.github.io/aether-gateway/docs/guides/feature-status/) defines the levels and shows what every label was tested against.

- **Multi-provider failover.** `Stable` Each model alias maps to an ordered chain of providers. Circuit breakers, retries and bulkheads (resilience4j) move traffic to the next healthy provider. Failover took 67.92 ms at p99 over 100 independent injected outages.
- **Exact-match response caching.** `Stable` Repeated identical requests are answered from Redis, with Postgres behind it, and cost nothing. Each API key has its own cache namespace, and caching is skipped for requests with `temperature > 0.3`, requests with tools, requests with image or document attachments, and any request that sends `X-Aether-No-Cache`. If the cache fails, requests go straight to the provider (fail-open).
- **Quotas and rate limits per API key.** `Stable` Monthly token budgets, rate limits and concurrency caps, enforced atomically in Redis. Tokens are reserved before the request and reconciled to the real count afterwards. If quota enforcement fails, requests are rejected rather than let through unmetered (fail-closed).
- **Cost on every response.** `Stable` `X-Aether-Cost-USD`, `X-Aether-Provider`, `X-Aether-Attempts`, `X-Aether-Failover-Chain` and `X-Aether-Quota-Remaining` headers. Prices come from a hot-reloadable [`cost-model.yaml`](aether-gateway/cost-model.yaml).
- **Streaming with cancellation.** `Stable` SSE in the same format as OpenAI's. When a client disconnects, the gateway cancels the upstream request, so you stop paying for tokens nobody will read.
- **Observability.** `Stable` Micrometer/Prometheus metrics and a pre-built Grafana dashboard covering latency by provider, cache hit rate, spend and spend avoided, breaker state, in-flight streams, top keys by cost, and errors. There is also a per-request log you can query.
- **Operator console and admin API.** `Stable` (admin API) `Beta` (console) Manage API keys (stored as salted hashes), a versioned prompt registry, cache stats and the request explorer. See [`console/README.md`](console/README.md).
- **Kubernetes-ready.** `Beta` A [Helm chart](charts/aether-gateway) and plain manifests in [`k8s/`](k8s/) with a PodDisruptionBudget, a NetworkPolicy and graceful SSE draining. In two real rolling updates, all 1,000 in-flight streams (500 per rollout) finished without a break.
- **Hot-reloadable routing.** `Stable` Edit `routing.yaml` and `POST /admin/routes/reload` applies it without a restart. Provider credentials are referenced by environment variable *name*, so the config file is safe to commit. Provider base URLs are checked against private network ranges (SSRF protection); a model you host yourself on a private address (local Ollama, in-cluster vLLM) is accepted once you list its host in `AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS`. See [self-hosted models](docs/guides/providers.md#self-hosted-models-ollama-vllm-and-others).
- **Encrypted provider credentials.** `Beta` Store provider keys AES-256-GCM encrypted through `/admin/provider-credentials` (master key from env, a mounted file or AWS KMS), reference them with `credentialsRef`, rotate without a restart, and let an API key bring its own provider key. Key-shaped strings are scrubbed from logs. See [stored provider credentials](docs/guides/security.md#stored-provider-credentials).
- **Tool calling.** `Stable` OpenAI-format `tools`, `tool_choice`, assistant `tool_calls` and `tool` results pass through end to end, streaming included (`delta.tool_calls`). Passed through unchanged to OpenAI-compatible providers, and translated to and from Anthropic's Messages API, Gemini's function calling (with JSON Schema converted to Gemini's subset) and Ollama's native `/api/chat`. Ollama can't force a tool call, so `tool_choice: "required"` or a named function gets a clear `400 tool_choice_not_supported` instead of being silently ignored. Tool-calling traffic is never cached.
- **Reversible PII redaction.** `Stable` Per API key, emails, phone numbers, cards (Luhn), IBANs (mod-97), SSNs, IP addresses and common secrets are swapped for placeholders like `[EMAIL_1]` before any provider sees them, then restored in the response, streaming included. Modes: `off`, `redact`, `mask`, `block`, with per-category toggles. See [usage](docs/guides/security.md#pii-redaction) and [ADR-012](docs/adr/012-reversible-pii-redaction.md).
- **Embeddings.** `Stable` OpenAI-compatible `POST /v1/embeddings` with the same auth, quotas, failover and cost headers as chat. Supported on OpenAI-compatible providers, Ollama and Gemini. Providers without embeddings support are skipped in the chain.
- **Provider adapters.** `Stable` or `Beta` per type (see the matrix below) Seven native adapters: OpenAI-compatible (OpenAI, Groq and others), Anthropic, Gemini, Ollama, AWS Bedrock (Anthropic models through InvokeModel), Bedrock Converse (any Bedrock model through the Converse API) and Google Vertex AI (publishers `anthropic` and `google`), plus the OpenAI-compatible adapter for anything that speaks the OpenAI format (LiteLLM, vLLM, TGI, and so on). When the same model is offered by more than one platform, one alias can fail over between them; see [the cross-cloud example](docs/design/routing-policy.md#example-one-model-across-clouds).
- **Three client APIs, one pipeline.** `Stable` (Chat Completions, Messages) `Beta` (Responses) Clients can call OpenAI Chat Completions (`/v1/chat/completions`), the OpenAI Responses API (`/v1/responses`) or the Anthropic-compatible `/v1/messages` (streaming and `count_tokens` included). All go through the same routing, failover, quotas, caching and cost headers, and either can be served by any provider in the chain.
- **Reasoning and provider prompt caching.** `Beta` `reasoning_effort` and `thinking` budgets reach OpenAI-compatible providers (as `reasoning_effort`), Gemini (as a thinking budget, with thoughts returned as `reasoning_content`) and Anthropic, Bedrock and Vertex (as `thinking`). `cache_control` markers reach Anthropic, Bedrock and Vertex today. Cache reads and writes are priced separately, and cache savings show up in headers and metrics.
- **Agent sessions and runaway guards.** `Stable` Tag requests with `X-Aether-Session-Id` to see an agent run's total cost, turns and timeline, and cap a session's spend, turns and tokens. Repeated identical tool calls are rejected as a loop.
- **Cost per end customer and feature.** `Beta` Tag requests with `X-Aether-Customer-Id` and `X-Aether-Feature-Id` to report spend per customer or product feature behind one key, and cap each customer's monthly spend with per-customer budgets (`429 customer_budget_exceeded`). See [cost attribution](docs/guides/cost.md#cost-attribution-per-customer-and-feature).
- **OpenTelemetry GenAI tracing.** `Beta` Spans and histograms that follow the OpenTelemetry GenAI semantic conventions, exported over OTLP when configured, with per-attempt child spans.
- **Budget forecasts and alerts.** `Stable` (forecasts) `Beta` (alerts) Month-end spend projections per key, and webhook or Slack alerts at budget thresholds.
- **Command-line client.** `Beta` The `aether` CLI manages keys, reloads routes, reports cost and follows the request log.
- **Spring Boot starter.** `Beta` Run routing, failover and resilience in-process inside an existing Spring Boot application, configured from `aether.*` properties and `routing.yaml`. Published to Maven Central as `io.github.ashish-codejourney:aether-spring-boot-starter`, for Spring Boot 4.1 on Java 21 or newer (from 1.7.0; earlier releases need Java 25); see [Spring Boot starter](https://ashish-codejourney.github.io/aether-gateway/docs/spring-boot-starter/). [`examples/support-assistant`](examples/support-assistant) is a sample application on the starter, tested with the TestKit, that runs with no provider key.

  ```kotlin
  implementation("io.github.ashish-codejourney:aether-spring-boot-starter:1.7.0")
  ```
- **Spring AI.** `Experimental` The optional `aether-spring-ai` module puts a Spring AI `ChatModel` and `EmbeddingModel` on the starter's router, so `ChatClient`, tool calling and streaming get failover across every provider a route lists; see [Spring AI](https://ashish-codejourney.github.io/aether-gateway/docs/guides/spring-ai/).
- **TestKit.** `Experimental` `aether-testkit` tests the code that calls a model on scripted and recorded providers behind the production router, without a gateway. Published to Maven Central from 1.7.0 as `io.github.ashish-codejourney:aether-testkit`. Start with the [quickstart](https://ashish-codejourney.github.io/aether-gateway/docs/guides/testkit-quickstart/); see [TestKit](https://ashish-codejourney.github.io/aether-gateway/docs/guides/testkit/).
- **TestKit for Spring tests.** `Experimental` `aether-testkit-spring` puts scripted providers behind an application's own routing file with one annotation, and records and replays the model calls of any Spring AI application, with no key and no network. Published to Maven Central from 1.7.0 as `io.github.ashish-codejourney:aether-testkit-spring`; see [TestKit in Spring tests](https://ashish-codejourney.github.io/aether-gateway/docs/guides/testkit-spring/).
- **MCP gateway.** `Beta` Register remote MCP servers once; clients reach them through `/mcp/{server}` with their Aether key, with per-key tool grants, credentials kept out of clients, and every tool call audited. See [MCP gateway](docs/guides/agents.md#mcp-gateway).
- **Batch API.** `Beta` (`Experimental` on Vertex and Bedrock) OpenAI's file and batch endpoints and Anthropic's Message Batches endpoints for offline work at batch prices, on every provider with a batch API (OpenAI-compatible, Anthropic, Gemini, Vertex, Bedrock), with the budget reserved up front, settled when the batch ends, and the same keys, request log and admin view. See [Batch API](docs/guides/api.md#batch-api).
- **Cost-aware tiered routing.** `Beta` A tiered route sends easy prompts to a cheap route and the rest to a strong one, with a heuristic or small-model classifier, a shadow mode for rollout, and estimated savings against always using the strong tier. See [tiered routing](docs/guides/routing.md#cost-aware-tiered-routing).
- **A/B and shadow traffic.** `Beta` Split real traffic between routes or prompt versions by weight, sticky per key or session; mirror a share of a route's requests to a candidate route off the client path, on its own daily budget, with optional judge-model scoring; compare cost, latency and error rate per arm and per shadow in the console. See [A/B split](docs/guides/routing.md#ab-traffic-split-between-routes) and [shadow traffic](docs/guides/routing.md#shadow-traffic).
- **Policy rules.** `Beta` Organisation-wide allow and deny rules on key tags, route and temperature in a hot-reloadable `policies.yaml`, with a dry-run mode. See [policy rules](docs/guides/security.md#policy-rules).
- **Per-key payload limits.** `Beta` Cap tool-result size and message count for long agent conversations, by rejecting or trimming old tool results. See [payload limits](docs/guides/cost.md#payload-limits-for-long-agent-conversations).
- **Per-key IP allowlists.** `Beta` Limit a key to the addresses or CIDR blocks it was issued for; anything else gets `403 ip_not_allowed` before quota or a provider is touched, with `X-Forwarded-For` and `Forwarded` honoured only from trusted proxies. See [per-key IP allowlists](docs/guides/security.md#per-key-ip-allowlists).
- **Spend anomaly alerts.** `Beta` Watch a key and get a webhook the moment its spend jumps far above its baseline; in block mode the key is paused (`429 key_paused_anomaly`) until an operator unpauses it. See [spend anomaly alerts](docs/guides/security.md#spend-anomaly-alerts).
- **Opt-in cost optimisations.** `Beta` Per route, cap output when the client sets no `max_tokens`, collapse whitespace outside code, drop duplicate system messages and compact large tool schemas; applied steps are reported in `X-Aether-Optimisations`. See [cost optimisations](docs/guides/cost.md#cost-optimisations-output-caps-and-prompt-cleanup).
- **Tool-result prompt-injection screening.** `Beta` Rule-based screening of tool output before it reaches a provider, to flag or block. See [tool-result screening](docs/guides/security.md#tool-result-screening-prompt-injection).
- **Canary tokens for system prompt leakage.** `Beta` A per-request marker in the system prompt; a response (streamed or not) that reveals it is flagged or blocked, per route. See [canary tokens](docs/guides/security.md#canary-tokens-system-prompt-leakage).
- **Prompt evaluation runs and promotion gate.** `Beta` Store a test set per prompt, run it against a version, and block alias promotion until the version passes. See [evaluating a prompt version](docs/guides/prompts.md#evaluating-a-prompt-version-before-promoting-it).
- **Audit export.** `Beta` A tamper-evident, hash-chained JSON Lines copy of the request log in S3-compatible storage, Google Cloud Storage or Azure Blob, or as OTLP log records. See [audit export](docs/guides/observability.md#audit-export-to-object-storage-or-otlp).
- **Default cloud credentials.** `Beta` `credentials: default` uses the AWS default chain (environment, profile, EKS IRSA, ECS/EKS container credentials, EC2 role) or Google ADC (key files, gcloud, workload identity federation, metadata server) for Bedrock and Vertex. See [cloud credentials](docs/guides/security.md#cloud-credentials-for-bedrock-and-vertex).
- **Provider-native token counting.** `Beta` `/v1/messages/count_tokens` and quota estimates use the provider's own count on Anthropic, Gemini, Vertex (`google`) and Bedrock, and fall back to an estimate elsewhere. See [token counting](docs/guides/api.md#anthropic-messages-api).
- **Per-key reasoning budget cap.** `Beta` `max_reasoning_budget_tokens` bounds `thinking` and `reasoning_effort` on every provider. See [reasoning](docs/guides/api.md#reasoning).
- **Azure OpenAI.** `Beta` `type: azure-openai` calls a resource's deployments (`/openai/deployments/{deployment}/...?api-version=`) or the `/openai/v1/` endpoint, with an `api-key` or Microsoft Entra ID tokens (client secret or managed identity). It uses the OpenAI translation, so a route can fail over between `openai` and `azure-openai`. See [Azure OpenAI](docs/guides/providers.md#azure-openai).
- **Images and documents.** `Beta` Image and PDF inputs in all three client formats, translated per provider, with a clear 400 where a provider cannot take them. See [images and documents](docs/guides/api.md#images-and-documents).

### Provider support

What each provider type supports today. `400` means the gateway refuses the request before calling that provider. The [full matrix](https://ashish-codejourney.github.io/aether-gateway/docs/guides/providers/#provider-support-matrix), with attachments, token counting, credentials and footnotes, is in the usage guide. A test (`ProviderSupportMatrixTest`) probes every adapter and fails if a checked cell here or there disagrees with the code. Maturity follows [feature status](https://ashish-codejourney.github.io/aether-gateway/docs/guides/feature-status/#provider-types): a type is `Stable` only when a live test against the real API covers chat, streaming, errors and tool calling; a type tested only against a stub server is `Beta`.

<!-- provider-support-matrix -->
| Provider type | Maturity | Chat | Streaming | Tool calling | Forced tool choice | Embeddings | Batch API | Structured output | Reasoning | Prompt-cache accounting | Images | Built-in pricing | Verified against |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| `openai-compatible` (also `openai`) | Stable | yes | yes | yes | yes | yes | yes | yes | yes (`reasoning_effort`) | reads cached tokens | inline and URL | yes | stub; opt-in live |
| `openrouter` | Beta | yes | yes | yes | yes | yes | no | yes | yes (`reasoning_effort`) | reads cached tokens | inline and URL | no | stub only |
| `mistral` | Beta | yes | yes | yes | yes | yes | no | yes | yes (`reasoning_effort`) | reads cached tokens | inline and URL | yes | stub only |
| `deepseek` | Beta | yes | yes | yes | yes | no | no | 400 | yes (`reasoning_effort`) | reads cached tokens | inline and URL | yes | stub only |
| `xai` | Beta | yes | yes | yes | yes | no | no | yes | yes (`reasoning_effort`) | reads cached tokens | inline and URL | yes | stub only |
| `together` | Beta | yes | yes | yes | yes | yes | no | yes | yes (`reasoning_effort`) | reads cached tokens | inline and URL | no | stub only |
| `groq` | Beta | yes | yes | yes | yes | no | yes | yes | yes (`reasoning_effort`) | reads cached tokens | inline and URL | yes | stub; opt-in live |
| `cohere` | Beta | yes | yes | yes | yes | yes | no | yes | 400 unless `high` | reads cached tokens | inline and URL | no | stub only |
| `gemini` | Beta | yes | yes | yes | yes | yes | yes (inline requests) | yes | yes | reads cached tokens | inline and URL | yes | stub; opt-in live |
| `vertex` (publisher `google`) | Beta | yes | yes | yes | yes | no | no; yes with `batchBucket` | yes | yes | reads cached tokens | inline only | no | stub only |
| `anthropic` | Beta | yes | yes | yes | yes | no | yes (Message Batches) | yes (not with tools or thinking) | yes | markers, reads and writes | inline and URL | yes | stub only |
| `vertex` (publisher `anthropic`) | Beta | yes | yes | yes | yes | no | no; yes with `batchBucket` | yes (not with tools or thinking) | yes | markers, reads and writes | inline only | no | stub only |
| `bedrock` | Beta | yes | yes | yes | yes | no | no; yes with `batchStorageUri` and `batchRoleArn` | yes (not with tools or thinking) | yes | markers, reads and writes | inline only | no | stub only |
| `bedrock-converse` | Beta | yes | yes | yes | yes (not `none`) | no | no; yes with `batchStorageUri` and `batchRoleArn` | 400 | 400 | reads and writes | inline only | no | stub only |
| `ollama` | Stable | yes | yes | yes | 400 | yes | no | yes | ignored | no | inline images only | no | stub; nightly live |
| `azure-openai` | Beta | yes | yes | yes | yes | yes | no | yes | yes (`reasoning_effort`) | reads cached tokens | inline and URL | yes (by model ID) | stub only |

### Semantic cache (experimental)

The gateway can also return a cached answer for a prompt that is *similar* to an earlier one. It embeds the prompt (all-MiniLM-L6-v2, running in-process), searches pgvector for near neighbours, and then applies a guard that rejects a match when the numbers, units, dates, named entities, negation or a small set of common opposites ("open"/"closed", "increased"/"decreased") differ.

It is not yet accurate enough to recommend for answers that need to be correct. On a 502-prompt hand-labelled corpus at the default 0.94 threshold with the guard on:

| | Measured |
|---|---|
| Hit rate | 14.47% (11 of 76 paraphrase pairs) |
| False-hit rate (a wrong cached answer served) | **0.0%** (0 of 50 adversarial pairs), in-sample |

Treat that 0% with suspicion. The guard's negation, spelled-out-number, unit and opposites checks were written after reading which of these 50 pairs got through, so it fits this corpus by construction. On 20 new adversarial pairs written after the guard was frozen, it rejected only 6. Opposites outside its short word list ("faster" vs "slower", "fixed" vs "variable" rate) and meaning-bearing common nouns ("finance team" vs "legal team") still pass. [Semantic cache correctness](https://ashish-codejourney.github.io/aether-gateway/docs/design/cache-correctness) covers the full analysis.

**Semantic matching is opt-in per route.** Exact-only caching is `semantic: false` in a route's `cache:` block in `routing.yaml`; the shipped example configs use it, so out of the box only identical requests are served from cache. (A `cache:` block that omits `semantic` keeps the older behaviour, exact plus semantic, so existing configs are unchanged.) Clients can raise the similarity threshold for a request with `X-Aether-Cache-Threshold`, but never lower it below the route's configured value. See [Routing policy](https://ashish-codejourney.github.io/aether-gateway/docs/design/routing-policy). On a semantic route, `cache.verify` can name a judge route that must confirm each near-match before it is served; a rejection, judge error or timeout falls back to the provider ([verified semantic cache](docs/guides/caching.md#verified-semantic-cache)).

## How it compares

LiteLLM and Portkey are mature, widely used gateways with much broader provider coverage. If you want the widest set of integrations today, start there. Aether is aimed at teams that want a small, readable JVM codebase with published, reproducible measurements of its own behaviour.

| | Aether Gateway | LiteLLM Proxy | Portkey AI Gateway |
|---|---|---|---|
| Self-hosted | Yes | Yes | Yes (managed service also available) |
| Language / runtime | Java 25, JVM | Python | TypeScript, Node.js |
| License | MIT | MIT for the open-source core; enterprise features licensed separately | MIT |
| Provider coverage | 7 native adapters + any OpenAI-compatible API | Very broad | Very broad |
| Reproducible benchmarks committed in the repo | Yes: [`BENCHMARKS.md`](BENCHMARKS.md), raw CSVs, `make bench` | Not assessed here | Not assessed here |

Competitor details may change. Check their own docs before you decide.

## Benchmarks

Every number below comes from a committed run. The full tables, methodology, caveats and raw CSVs are in **[`BENCHMARKS.md`](BENCHMARKS.md)**, and you can reproduce them with `make bench`.

| Metric | Result | Target |
|---|---|---|
| Gateway overhead on a cache miss, p95 | 6.24 ms | < 15 ms |
| Cache-hit end-to-end latency, p95 | 8.9 ms | < 50 ms |
| Failover latency, p99 (100 independent trials) | 67.92 ms | < 500 ms |
| Quota accuracy, 100 concurrent requests | 0 over-issue | 0 |
| Broken streams during rolling K8s update | 0 of 1,000 | 0 |
| Semantic cache hit rate (0.94 threshold, guard on) | 14.47% | ≥ 35% (not met) |
| Semantic cache false-hit rate | 0.0% on the labelled corpus (in-sample; 6 of 20 new adversarial pairs caught) | ≤ 5% (not shown out of sample) |
| Concurrent streams on 2 vCPU / 4 GB | 37.1% failures at 2,000 | ≥ 2,000 (not met) |

## Architecture

```mermaid
flowchart TB
    Client["OpenAI-compatible client SDK<br/>(baseUrl override)"]

    subgraph Gateway["Aether Gateway"]
        direction TB
        AuthN["1. AuthN<br/>API key to KeyCtx"]
        Quota["2. Quota<br/>Redis token bucket, Lua, atomic"]
        Prompt["3. Prompt resolution<br/>registry, versioned"]
        Cache["4. Semantic cache lookup<br/>embed to ANN to threshold"]
        Router["5. Router<br/>policy to provider chain"]
        Resilience["6. Resilience<br/>breaker / retry / bulkhead"]
        Adapter["7. Provider adapter<br/>normalise req/resp"]
        Stream["8. Stream pump<br/>SSE relay + cancellation"]
        Accounting["9. Accounting (async)<br/>tokens, cost, cache write"]

        AuthN --> Quota --> Prompt --> Cache --> Router --> Resilience --> Adapter --> Stream --> Accounting
    end

    Redis[("Redis<br/>quotas, breaker hints")]
    Postgres[("Postgres + pgvector<br/>cache, logs, registry")]
    Ollama["Ollama (local)"]
    Groq["Groq"]
    Gemini["Gemini"]
    Mock["MockProvider<br/>(fault injection)"]

    Client --> AuthN
    Quota <--> Redis
    Cache <--> Postgres
    Adapter --> Ollama
    Adapter --> Groq
    Adapter --> Gemini
    Adapter --> Mock

    Accounting --> Micrometer["Micrometer / OTel"]
```

The core follows a hexagonal (ports and adapters) layout. `gateway-core` depends only on the JDK, and ArchUnit tests enforce that. See the [architecture diagram](https://ashish-codejourney.github.io/aether-gateway/docs/design/architecture-diagram) and [module boundaries](https://ashish-codejourney.github.io/aether-gateway/docs/design/module-boundaries).

## Design decisions

| Decision | Why |
|---|---|
| [WebFlux for streaming, virtual threads elsewhere](https://ashish-codejourney.github.io/aether-gateway/docs/adr/webflux-streaming-mvc-virtual-threads-elsewhere) | Passing a client's cancellation through to the provider needs Reactor's operator chain. Nothing else on the request path needs non-blocking I/O. |
| [Local circuit breakers + Redis advisory hint](https://ashish-codejourney.github.io/aether-gateway/docs/adr/circuit-breaker-state-local-with-redis-advisory-hint) | Replicas share a hint about provider health without needing distributed consensus. |
| [Fail-open cache, fail-closed quota](https://ashish-codejourney.github.io/aether-gateway/docs/adr/fail-open-cache-fail-closed-quota) | A cache outage should only lose savings. A quota outage must never let unmetered spend through. |
| [Reserve-then-reconcile token quotas](https://ashish-codejourney.github.io/aether-gateway/docs/adr/reservation-and-reconciliation-for-token-quotas) | Output tokens are unknown until the response finishes, so tokens are reserved up front and corrected afterwards. |
| [Similarity threshold + entity/numeric guard](https://ashish-codejourney.github.io/aether-gateway/docs/design/cache-correctness) | Similarity alone can't tell "what is 2+2" from "what is 2+3". |
| [Reversible PII redaction before the provider](https://ashish-codejourney.github.io/aether-gateway/docs/adr/reversible-pii-redaction) | Placeholders go upstream; the mapping lives only in request memory, and the cache only ever sees the placeholder form. |
| [Graceful SSE drain on Kubernetes](https://ashish-codejourney.github.io/aether-gateway/docs/design/kubernetes-deployment) | Readiness fails before liveness, and `preStop` gives the Service time to stop sending new traffic, so in-flight streams finish. |

All ADRs are on the [docs site](https://ashish-codejourney.github.io/aether-gateway/).

## Roadmap

Planned work is tracked in [GitHub issues](https://github.com/Ashish-CodeJourney/aether-gateway/issues), ordered by the `priority: P0` (correctness and trust), `priority: P1` (adoption), `priority: P2` (security and governance), `priority: P3` (finishing first increments), `priority: P4` (cache refinements) and `priority: last` labels. The maturity labels above and [feature status](https://ashish-codejourney.github.io/aether-gateway/docs/guides/feature-status/) say what is proven; the "Not yet" notes in the [guides](docs/usage.md) say what is still missing.

- **Entity guard improvements**: negation, spelled-out numbers, units and common opposites are done. Next are a held-out adversarial set measured with embeddings, and a model-based check (NER or a cross-encoder re-ranker) for opposites and common nouns that a word list can't cover.

## Non-goals

- Training, fine-tuning or serving models.
- An end-user chat UI. The console is an operator tool.
- Billing, invoicing or payments.
- Agent frameworks or RAG pipelines.
- Fine-grained RBAC beyond API-key scopes.
- Multi-region deployment or database sharding.

## Development

```bash
cd aether-gateway
./gradlew test integrationTest            # unit + Testcontainers integration tests
./gradlew :gateway-acceptance-tests:test  # Cucumber acceptance suite
./gradlew :gateway-acceptance-tests:acceptanceTestLite  # same suite against a lite-mode gateway
```

To find where a new provider adapter or route type belongs, see [module boundaries](https://ashish-codejourney.github.io/aether-gateway/docs/design/module-boundaries).

## Contributing

Contributions are welcome. Read [`CONTRIBUTING.md`](CONTRIBUTING.md) for the workflow and testing expectations: tests come first and run against real infrastructure through Testcontainers. Everyone taking part follows the [Code of Conduct](CODE_OF_CONDUCT.md).

## Security

Please report vulnerabilities privately, as described in [`SECURITY.md`](SECURITY.md), rather than in a public issue.

## License

[MIT](LICENSE) © Ashish Vaghela.
