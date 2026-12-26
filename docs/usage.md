---
title: Guides
description: "Task-focused guides to every gateway feature, by topic."
sidebar:
  order: 3
---

The usage guide has been split into one page per topic:

- **[Providers](guides/providers.md)** - the provider support matrix, OpenAI-compatible presets and Azure OpenAI.
- **[API](guides/api.md)** - chat completions, the Responses and Messages APIs, embeddings, batches, tools, images, structured output, reasoning and response headers.
- **[Routing](guides/routing.md)** - cost-aware tiered routing, A/B splits and shadow traffic.
- **[Caching](guides/caching.md)** - per-request cache control, template-aware keys, the verified semantic cache and provider prompt caching.
- **[Cost](guides/cost.md)** - signed receipts, cost attribution, per-customer budgets, cost optimisations and payload limits.
- **[Security](guides/security.md)** - authentication, IP allowlists, spend anomaly alerts, PII redaction, tool-result screening, canary tokens, policy rules, stored and cloud credentials.
- **[Agents](guides/agents.md)** - agent sessions with run guards, and the MCP gateway.
- **[Prompts](guides/prompts.md)** - the prompt registry and prompt evaluations.
- **[Observability](guides/observability.md)** - dashboards, health checks, the metrics reference, GenAI traces, budget alerts and audit export.
- **[Admin API](guides/admin-api.md)** - every `/admin/**` endpoint.
- **[Deploying](guides/deploying.md)** - Docker Compose, Kubernetes and the Spring Boot starter.
- **[Feature status](guides/feature-status.md)** - which features and provider types are Stable, Beta or Experimental, and what each label was tested against.

## Where each section moved

| Former section | Now in |
|---|---|
| Making a request | [API](guides/api.md#making-a-request) |
| Provider support matrix | [Providers](guides/providers.md#provider-support-matrix) |
| OpenAI-compatible presets | [Providers](guides/providers.md#openai-compatible-presets) |
| Azure OpenAI | [Providers](guides/providers.md#azure-openai) |
| Tool calling | [API](guides/api.md#tool-calling) |
| Images and documents | [API](guides/api.md#images-and-documents) |
| Sampling and output length | [API](guides/api.md#sampling-and-output-length) |
| Structured output | [API](guides/api.md#structured-output) |
| Provider prompt caching and reasoning | [API](guides/api.md#reasoning) |
| OpenAI Responses API | [API](guides/api.md#openai-responses-api) |
| Anthropic Messages API | [API](guides/api.md#anthropic-messages-api) |
| Embeddings | [API](guides/api.md#embeddings) |
| Batch API | [API](guides/api.md#batch-api) |
| Authentication | [Security](guides/security.md#authentication) |
| Response headers | [API](guides/api.md#response-headers) |
| Signed cost and savings receipts | [Cost](guides/cost.md#signed-cost-and-savings-receipts) |
| Agent sessions and runaway guards | [Agents](guides/agents.md#agent-sessions-and-runaway-guards) |
| Cost attribution per customer and feature | [Cost](guides/cost.md#cost-attribution-per-customer-and-feature) |
| Cost-aware tiered routing | [Routing](guides/routing.md#cost-aware-tiered-routing) |
| A/B traffic split between routes | [Routing](guides/routing.md#ab-traffic-split-between-routes) |
| Payload limits for long agent conversations | [Cost](guides/cost.md#payload-limits-for-long-agent-conversations) |
| Per-key IP allowlists | [Security](guides/security.md#per-key-ip-allowlists) |
| Spend anomaly alerts | [Security](guides/security.md#spend-anomaly-alerts) |
| Cost optimisations: output caps and prompt cleanup | [Cost](guides/cost.md#cost-optimisations-output-caps-and-prompt-cleanup) |
| Controlling the cache per request | [Caching](guides/caching.md#controlling-the-cache-per-request) |
| Verified semantic cache | [Caching](guides/caching.md#verified-semantic-cache) |
| The prompt registry | [Prompts](guides/prompts.md#the-prompt-registry) |
| Admin API | [Admin API](guides/admin-api.md) |
| Stored provider credentials | [Security](guides/security.md#stored-provider-credentials) |
| MCP gateway | [Agents](guides/agents.md#mcp-gateway) |
| PII redaction | [Security](guides/security.md#pii-redaction) |
| Tool-result screening (prompt injection) | [Security](guides/security.md#tool-result-screening-prompt-injection) |
| Canary tokens (system prompt leakage) | [Security](guides/security.md#canary-tokens-system-prompt-leakage) |
| Policy rules | [Security](guides/security.md#policy-rules) |
| Observability | [Observability](guides/observability.md) |
| Cloud credentials for Bedrock and Vertex | [Security](guides/security.md#cloud-credentials-for-bedrock-and-vertex) |
| Deploying | [Deploying](guides/deploying.md#kubernetes) |
| Embedding the gateway in a Spring Boot application | [Deploying](guides/deploying.md#embedding-in-a-spring-boot-application) |
