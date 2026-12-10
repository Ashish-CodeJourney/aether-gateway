---
title: Introduction
sidebar:
  order: 1
---

**Aether Gateway is a self-hosted control plane that sits between your applications and LLM providers.** Point an existing OpenAI-compatible SDK at it instead of at a provider directly, and it transparently handles:

- **Routing and failover** across multiple providers (OpenAI, Anthropic, Gemini, Groq, Ollama, AWS Bedrock, Google Vertex AI, or any OpenAI-compatible endpoint), with circuit breakers, retries, and bulkheads so a failing provider doesn't take your application down with it. Streaming requests fail over too, up to their first chunk, and `X-Aether-Failover-Chain` shows every provider that was tried.
- **Response caching** - identical requests are answered from Redis (with Postgres behind it) instead of hitting a provider again, cutting both latency and cost. Semantic matching of near-duplicate prompts (Postgres + pgvector, with a guard against false hits) is an opt-in per route; the shipped configs set `cache.semantic: false` for exact-only caching (see [Semantic cache correctness](/docs/design/cache-correctness)).
- **Tool calling and embeddings** - OpenAI-format `tools` and `tool_calls` pass through, streaming included, and `POST /v1/embeddings` gets the same authentication, quotas, failover and cost headers as chat.
- **Quota enforcement** - per-API-key rate limits, concurrency caps, and monthly token budgets, enforced atomically before a request is ever dispatched.
- **Cost accounting** - every request's real (or avoided, on a cache hit) cost is computed from the token usage the provider reports (streams included) and a configurable per-model price sheet, and exposed in response headers, logs, and a Grafana dashboard.
- **A versioned prompt registry** - name a prompt, version it, and roll a production alias back to a previous version instantly, with no gateway restart.
- **An operator console** - a small internal UI for API keys, the prompt registry, cache stats, and a request log explorer.
- **Agent and governance features** - an [MCP gateway](/docs/guides/agents/#mcp-gateway) with per-key tool grants, [policy rules](/docs/guides/security/#policy-rules), [per-key payload limits](/docs/guides/cost/#payload-limits-for-long-agent-conversations), [tool-result prompt-injection screening](/docs/guides/security/#tool-result-screening-prompt-injection) and [audit export to object storage or OTLP](/docs/guides/observability/#audit-export-to-object-storage-or-otlp).
- **Routing and cost controls** - [cost-aware tiered routing](/docs/guides/routing/#cost-aware-tiered-routing), [A/B traffic splits](/docs/guides/routing/#ab-traffic-split-between-routes), the [Batch API](/docs/guides/api/#batch-api) and a [per-key reasoning budget cap](/docs/guides/api/#reasoning).
- **Prompt evaluation** - run a test set against a prompt version and [gate alias promotion](/docs/guides/prompts/#evaluating-a-prompt-version-before-promoting-it) on the result.

The engineering value here isn't in calling models - it's in everything *around* the call: streaming concurrency, distributed state, resilience patterns, cache-correctness tradeoffs, and measured performance under real Kubernetes orchestration.

## Where to go next

- **[Getting Started](/docs/getting-started)** - bring up the whole stack locally and make your first request in under a minute.
- **[Guides](/docs/usage)** - task-focused pages by topic: [providers](/docs/guides/providers/), the [API](/docs/guides/api/), [routing](/docs/guides/routing/), [caching](/docs/guides/caching/), [cost](/docs/guides/cost/), [security](/docs/guides/security/), [agents](/docs/guides/agents/), [prompts](/docs/guides/prompts/), [observability](/docs/guides/observability/), the [admin API](/docs/guides/admin-api/) and [deploying](/docs/guides/deploying/).
- **[Configuration reference](/docs/configuration)** - every environment variable and `aether.*` property, with defaults.
- **[Architecture Decisions](/docs/adr/hexagonal-module-layout)** - the significant, hard-to-reverse technical decisions and the reasoning behind each.
- **[Design Docs](/docs/design/api-contract)** - narrative documentation of how specific subsystems actually work.
- **[Requirements index](/docs/design/requirements)** - what every `F4.5`-style identifier in the source comments and tests actually means, and where it is implemented and proven.

## Reproducing the numbers

Every benchmark result cited anywhere in these docs is real, measured, and reproducible via `make bench` against a real running stack - see [`BENCHMARKS.md`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/BENCHMARKS.md) in the repository for the full tables and raw data.

## License and contributing

Aether Gateway is released under the [MIT License](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/LICENSE). Contributions are welcome - see [CONTRIBUTING.md](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/CONTRIBUTING.md) for the development setup, conventions, and PR process, the [Code of Conduct](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/CODE_OF_CONDUCT.md) for how the project expects people to treat each other, and the [Security Policy](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/SECURITY.md) for how to report a vulnerability.
