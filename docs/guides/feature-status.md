---
title: Feature status
description: "How mature each gateway feature and provider type is (Stable, Beta or Experimental), and what each label was tested against."
---

Not every feature is equally proven. Each feature and provider type carries one of three labels. This page defines them and shows the evidence behind every label, so you can decide what to rely on.

## Maturity levels

### Stable

Covered by unit, integration and acceptance tests, and exercised against the real dependency it talks to (real Postgres and Redis, a real HTTP provider process), or it needs none. Behaviour and configuration are not expected to change in a minor release. Quotas, failover and timeouts, and the request log are still Stable although 1.7.0 made corrective changes to their behaviour, listed in that release's upgrade notes.

### Beta

Complete and tested, but either only against a stub or emulator of the service it talks to, or too new to have real-world mileage: it shipped, or got its last large change, in the December 2026 releases (1.4.0 to 1.7.0). Expect it to work as documented; expect rough edges the tests did not reach.

### Experimental

The newest work, or a feature with a measured accuracy limit. The API, configuration or behaviour may change in a minor release. Off unless you turn it on.

## How the labels are assigned

Labels come from what is in the repository, not from intent:

| Term used below | Meaning |
|---|---|
| unit | JUnit tests with no infrastructure |
| integration | Testcontainers tests against real Postgres 17 with pgvector and real Redis 8 |
| acceptance | Cucumber scenarios sent over HTTP to the built gateway and a stub provider, each its own process, with real Postgres and Redis. The same suite also runs against lite mode. The `m…` names are feature files in `gateway-acceptance-tests` |
| stub | A local HTTP server replaying the service's documented wire format |
| emulator | A third-party stand-in for a cloud service (MinIO, fake-gcs-server, Azurite) |
| live | The real service |

- When the evidence is mixed, the lower label wins.
- A label describes the gateway's own testing, not the quality of the provider behind it.
- No pull request or push build calls a live LLM provider. Live tests are opt-in and run only when their credentials are set. A nightly workflow runs a live suite per provider type: against Ollama on every run, because the workflow starts it on its own runner and needs no credentials, and against each hosted provider once that provider's secrets are added; none are yet ([Live verification](live-verification.md)).
- A feature that translates requests per provider (tool calling, images, reasoning) is as mature as the provider type serving it; see [provider types](#provider-types).

## Core request path

Every request passes through these, and every acceptance scenario exercises them.

| Feature | Maturity | Tested against |
|---|---|---|
| [Chat completions](api.md#making-a-request) (`/v1/chat/completions`) | [Stable](#stable) | Acceptance `m0_basic_forwarding` and every other scenario; Compose and lite image smoke tests in CI; the Vercel AI SDK, LangChain and LlamaIndex examples run against a lite gateway in CI |
| Streaming (SSE) with upstream cancellation | [Stable](#stable) | Acceptance `m1_streaming`; 1,000 in-flight streams across two rolling updates, 0 broken ([benchmarks](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/BENCHMARKS.md)). Not met: 2,000 concurrent streams on 2 vCPU / 4 GB |
| [Failover, retries, circuit breakers and bulkheads](../design/routing-policy.md) | [Stable](#stable) | Acceptance `m2_routing_and_resilience`; [one failure table](routing.md#which-failures-fail-over) run against every built-in provider type for chat, streams and embeddings; integration test of the shared breaker hint on real Redis; failover p99 67.92 ms over 100 injected outages. [Timeouts](routing.md#timeouts) on every upstream call: acceptance `m17_upstream_timeouts`, and every built-in provider type run against a provider that accepts a connection and never answers |
| `routing.yaml` and hot reload | [Stable](#stable) | Acceptance `m2_routing_and_resilience` and `m9_ssrf_protection`; unit |
| [API keys and authentication](security.md#authentication) | [Stable](#stable) | Integration on real Postgres; acceptance `m3_quotas_and_rate_limiting` and `m7_prompt_registry` (gateway keys cannot reach admin endpoints) |
| Quotas: token budgets, rate limits and concurrency caps | [Stable](#stable) | Acceptance `m3_quotas_and_rate_limiting`; integration on real Redis, including a fail-closed test that stops the Redis container mid-run; 0 over-issue across 100 concurrent requests |
| [Exact-match response cache](caching.md) | [Stable](#stable) | Acceptance `m4_semantic_cache` (exact-only and key-namespace scenarios); integration on real Redis and Postgres; cache-hit p95 8.9 ms |
| [Cost headers](api.md#response-headers) and the price sheet | [Stable](#stable) | Acceptance `m5_observability` (cost from the price sheet, streamed usage) and `m7_prompt_registry` (price sheet reload); unit |
| [Tool calling](api.md#tool-calling) | [Stable](#stable) | Acceptance `m10_tool_calling`; live tool-call tests on the OpenAI-compatible, Gemini and Ollama adapters, nightly for Ollama |
| [Embeddings](api.md#embeddings) (`/v1/embeddings`) | [Stable](#stable) | Acceptance `m10_embeddings`; live embeddings test on the OpenAI-compatible adapter, and nightly on the Ollama adapter |

## Client APIs and request features

| Feature | Maturity | Tested against |
|---|---|---|
| [Anthropic Messages API](api.md#anthropic-messages-api) (`/v1/messages`) | [Stable](#stable) | Acceptance `m11_anthropic_messages`; the Anthropic SDK examples (Node and Python) run against a lite gateway in CI |
| [OpenAI Responses API](api.md#openai-responses-api) (`/v1/responses`) | [Beta](#beta) | Acceptance `m12_responses_api`; since 1.4.0; no SDK example in CI. `store`, `previous_response_id` and hosted tools are refused |
| [Images and documents](api.md#images-and-documents) | [Beta](#beta) | Acceptance `m14_multimodal_content`; per-provider translation against stubs only; since 1.4.0 |
| [Structured output](api.md#structured-output), [reasoning](api.md#reasoning) and [sampling options](api.md#sampling-and-output-length) | [Beta](#beta) | Unit and adapter contract tests against stubs; `ProviderSupportMatrixTest` probes every adapter; `ParameterContractTest` sends every sampling parameter through every provider type; acceptance `m19_request_parameters` for forwarded, ignored and strict parameters |
| Provider-native token counting | [Beta](#beta) | Adapter tests against stubs; the acceptance suite covers only the estimate fallback |
| [Batch API](api.md#batch-api) (`/v1/batches`, `/v1/files`, `/v1/messages/batches`) | [Beta](#beta) | Acceptance `m15_batch_api` against the stub provider's batch endpoints; batch store integration on real Postgres; the OpenAI, Anthropic and Gemini batch clients against stubs. No batch has run on a real provider |
| Batch API on Vertex and Bedrock (bucket-backed) | [Experimental](#experimental) | Stubs for both the provider and its object storage; added in 1.6.0, with two accounting fixes in the same release; never run against the real cloud |

## Routing

| Feature | Maturity | Tested against |
|---|---|---|
| [Cost-aware tiered routing](routing.md#cost-aware-tiered-routing) | [Beta](#beta) | Acceptance `m14_tiered_routing`; a savings simulation in `gateway-bench`; completed in 1.6.0. Reported savings are estimates |
| [A/B split](routing.md#ab-traffic-split-between-routes) between routes and prompt versions | [Beta](#beta) | Acceptance `m15_ab_split` and `m15_shadow_and_prompt_ab`; completed in 1.6.0 |
| [Shadow traffic](routing.md#shadow-traffic) | [Beta](#beta) | Acceptance `m15_shadow_and_prompt_ab`; shadow store integration on real Postgres; new in 1.6.0. Streamed requests are mirrored but not judged |

## Caching

| Feature | Maturity | Tested against |
|---|---|---|
| Exact-match response cache | [Stable](#stable) | See [core request path](#core-request-path) |
| [Template-aware cache keys](caching.md#caching-a-stable-template-with-variable-slots) | [Beta](#beta) | One acceptance scenario in `m7_prompt_registry`; unit; new in 1.6.0 |
| [Provider prompt caching](caching.md#provider-prompt-caching) (`cache_control`, cache-token pricing) | [Beta](#beta) | Adapter tests against stubs only |
| Semantic cache | [Experimental](#experimental) | Acceptance `m4_semantic_cache` with the real embedding model and pgvector. Measured: 14.47% hit rate against a 35% target; the guard rejected 6 of 20 adversarial pairs written after it was frozen ([cache correctness](../design/cache-correctness.md)). Opt-in per route |
| [Verified semantic cache](caching.md#verified-semantic-cache) | [Experimental](#experimental) | Unit tests with a stub judge; no acceptance scenario; new in 1.6.0; built on the semantic cache |

## Cost

| Feature | Maturity | Tested against |
|---|---|---|
| Cost headers and the price sheet | [Stable](#stable) | See [core request path](#core-request-path) |
| [Budget forecasts](observability.md#budget-forecasts-and-alerts) | [Stable](#stable) | Acceptance `m11_budget_forecast`; unit; since 1.3.0 |
| Budget alerts (webhook, Slack) | [Beta](#beta) | Delivery and retry against a stub webhook; dedupe integration on real Redis; never sent to a real Slack workspace |
| [Signed cost receipts](cost.md#signed-cost-and-savings-receipts) | [Beta](#beta) | Unit, including signature verification, and the CLI's `receipt verify`; no acceptance scenario; 1.5.0, streamed responses in 1.6.0 |
| [Cost attribution per customer and feature](cost.md#cost-attribution-per-customer-and-feature) | [Beta](#beta) | Unit; request-log contract tests on real Postgres; since 1.5.0 |
| [Per-customer monthly budgets](cost.md#per-customer-monthly-budgets) | [Beta](#beta) | Acceptance `m16_customer_budgets`; integration on real Redis and Postgres; new in 1.6.0 |
| [Payload limits](cost.md#payload-limits-for-long-agent-conversations) | [Beta](#beta) | Acceptance `m13_payload_limits`; integration on real Postgres; completed in 1.6.0 |
| [Cost optimisations](cost.md#cost-optimisations-output-caps-and-prompt-cleanup) | [Beta](#beta) | Unit only; no acceptance scenario; since 1.5.0 |

## Security and governance

| Feature | Maturity | Tested against |
|---|---|---|
| API keys and authentication | [Stable](#stable) | See [core request path](#core-request-path) |
| [PII redaction](security.md#pii-redaction) | [Stable](#stable) | Acceptance `m11_pii_redaction`; policy store integration on real Postgres; since 1.3.0. Pattern-based: it finds the listed categories only |
| [Per-key IP allowlists](security.md#per-key-ip-allowlists) | [Beta](#beta) | Acceptance `m14_ip_allowlist`; allowlist store integration on real Postgres; since 1.5.0 |
| [Provider host allow-list](providers.md#self-hosted-models-ollama-vllm-and-others) for self-hosted models on private addresses | [Beta](#beta) | Acceptance `m9_ssrf_protection`; unit; a lite gateway container in front of a real Ollama server, refused without the setting and serving chat and streaming with it, [nightly](live-verification.md#the-gateway-in-front-of-ollama) and run by hand before that. Beta because it is new after 1.6.0; not run against vLLM or inside Kubernetes |
| [Spend anomaly alerts](security.md#spend-anomaly-alerts) | [Beta](#beta) | Acceptance `m14_spend_anomaly`; integration on real Postgres and Redis; completed in 1.6.0 |
| [Stored provider credentials](security.md#stored-provider-credentials) and bring-your-own-key | [Beta](#beta) | Acceptance `m16_provider_credentials`; credential store integration on real Postgres; completed in 1.6.0. The AWS KMS master-key source is tested against a stub only |
| [Tool-result screening](security.md#tool-result-screening-prompt-injection) | [Beta](#beta) | Acceptance `m14_tool_result_screening`; rule-based, with an optional model classifier tested against a stub; completed in 1.6.0 |
| [Canary tokens](security.md#canary-tokens-system-prompt-leakage) | [Beta](#beta) | Unit only; no acceptance scenario; since 1.5.0 |
| [Policy rules](security.md#policy-rules) | [Beta](#beta) | Acceptance `m15_policy_rules`; completed in 1.6.0 |
| [Default cloud credentials](security.md#cloud-credentials-for-bedrock-and-vertex) for Bedrock and Vertex | [Beta](#beta) | Stub token and metadata endpoints; the SigV4 signer is checked against AWS's published test vectors. Never used against AWS or Google: tested against stubs only, and anyone with an account can run the [live suite](live-verification.md#running-it) |

## Agents and tools

| Feature | Maturity | Tested against |
|---|---|---|
| [Agent sessions and runaway guards](agents.md#agent-sessions-and-runaway-guards) | [Stable](#stable) | Acceptance `m11_agent_sessions`; integration on real Redis and Postgres; since 1.3.0 |
| [MCP gateway](agents.md#mcp-gateway) | [Beta](#beta) | Acceptance `m13_mcp_gateway` against a stub MCP server; registry, grants, audit log and rate limit integration on real Postgres and Redis; completed in 1.6.0. Not run against third-party MCP servers |

## Prompts and evaluation

| Feature | Maturity | Tested against |
|---|---|---|
| [Prompt registry](prompts.md#the-prompt-registry) | [Stable](#stable) | Acceptance `m7_prompt_registry`; registry integration on real Postgres |
| [Prompt evaluations and the promotion gate](prompts.md#evaluating-a-prompt-version-before-promoting-it) | [Beta](#beta) | Acceptance `m15_prompt_evaluation`; evaluation store integration on real Postgres; judge expectations against a stub judge; completed in 1.6.0 |

## Observability

| Feature | Maturity | Tested against |
|---|---|---|
| [Metrics](observability.md#metrics-reference), Grafana dashboard, [health checks](observability.md#health-checks) and the request log | [Stable](#stable) | Acceptance `m5_observability`; request log integration on real Postgres, partition maintenance included; a test fails the build when a metric is missing from the reference |
| [OpenTelemetry GenAI traces](observability.md#opentelemetry-genai-traces) | [Beta](#beta) | Unit tests on the recorded spans and histograms; OTLP export is not tested against a collector |
| [Audit export](observability.md#audit-export-to-object-storage-or-otlp) to S3-compatible storage | [Beta](#beta) | Acceptance `m16_audit_export`; integration against MinIO, not AWS S3 |
| Audit export to Google Cloud Storage and Azure Blob | [Beta](#beta) | Integration against emulators (fake-gcs-server, Azurite); Azure Blob takes account keys only; new in 1.6.0 |
| Audit export as OTLP log records | [Beta](#beta) | Integration against a real OpenTelemetry Collector container; new in 1.6.0 |

## Operations and deployment

| Feature | Maturity | Tested against |
|---|---|---|
| [Lite mode](../design/lite-mode.md) (one container, in memory or SQLite) | [Stable](#stable) | The whole acceptance suite runs against a lite gateway in CI; its in-memory and SQLite adapters share contract tests with the Postgres and Redis ones; image smoke test and a restart-durability test in CI. One replica by design |
| [Docker Compose stack](deploying.md#docker-compose-on-one-host) | [Stable](#stable) | Smoke test in CI on every build. The shipped file is a demo setup; see the [production checklist](production.md) |
| [Admin API](admin-api.md) | [Stable](#stable) | Keys, prompts, cache stats, the request log and reloads: acceptance `m7_prompt_registry` and the scenarios that set up keys. An endpoint for a Beta feature is Beta |
| [Kubernetes manifests](deploying.md#plain-manifests) (`k8s/`) | [Beta](#beta) | Two rolling updates measured on a single-node kind cluster (1,000 streams, 0 broken). Not exercised in CI or on a managed cluster |
| [Helm chart](deploying.md#helm-chart) (`charts/aether-gateway`) | [Beta](#beta) | Linted, rendered and schema-validated in CI; installed in lite mode on a kind cluster in CI, serving a request. Full mode was installed on kind by hand. The Ingress, ServiceMonitor, NetworkPolicy and autoscaler it can render were not exercised on a cluster |
| [Spring Boot starter](../spring-boot-starter.md) | [Beta](#beta) | Unit and auto-configuration tests; a sample application that fails over between two stub providers. Routing, failover and resilience only; see [what it does not do](../spring-boot-starter.md#what-this-first-version-does-not-do) |
| [Request builder and stream collector](../spring-boot-starter.md#calling-the-model) (`ChatCompletionRequest.builder`, `StreamCollector`) | [Experimental](#experimental) | Unit tests, and a test that reads a stream from every built-in provider type on a stub and compares it with the answer that is not streamed, through a tool-calling round trip. New in 1.7.0, so names may change |
| [Custom provider types](../spring-boot-starter.md#custom-provider-types) (`ProviderAdapterFactory` beans) | [Experimental](#experimental) | Unit tests of the factory port, the built-in factory and the resolver; an auto-configuration test in the starter and a test that starts a lite gateway, each registering a factory bean for a made-up type and routing a request to it. New in 1.7.0, so the interface may change; the published gateway image cannot load a plug-in jar |
| [TestKit](testkit.md) (`aether-testkit`) | [Experimental](#experimental) | Unit tests, including a parity test of its simulated failures against the real OpenAI-compatible adapter on a stub, and a parallel-execution test of the JUnit 5 extension. [Cassettes](testkit.md#record-and-replay): recorded through the real OpenAI-compatible and Anthropic adapters against stub servers and replayed offline through the router, each replayed in a gateway of the other type. No cassette has been recorded against a real provider API. New in 1.7.0; the API and the cassette format may change |
| [TestKit in Spring tests](testkit-spring.md) (`aether-testkit-spring`) | [Experimental](#experimental) | The slice on a routing file naming every built-in provider type, shared contexts under parallel execution, recording and replay through the starter's own adapter on a stub; a Spring AI application's chat, stream and tool call recorded through the real `OpenAiChatModel` on a stub and replayed with no key and no network; six Spring AI model starters start without a key; starter-only and Spring-AI-only classpaths. Used by the sample application's tests in CI. No cassette has been recorded against a real provider API. New in 1.7.0; the API may change |
| [Spring AI `ChatModel` and `EmbeddingModel`](spring-ai.md) (`aether-spring-ai`) | [Experimental](#experimental) | Contract tests on the TestKit's scripted providers behind the real router: calls, streaming, tool calls through Spring AI's `ChatClient`, structured output, embeddings, failover and error mapping; a Spring Boot application test on the starter. Never run against a real provider. New in 1.7.0; the API may change |
| [`aether` CLI](../cli.md) | [Beta](#beta) | Unit tests against a stub admin API; not run against a gateway in CI |
| Operator console | [Beta](#beta) | One component test; otherwise checked by hand against a running gateway |

## Provider types

A provider type is Stable when a live test against the real API covers plain chat, streaming, errors and tool calling. Every adapter also passes the shared contract suite against a stub replaying that provider's wire format. The [provider support matrix](providers.md#provider-support-matrix) shows what each type supports; `ProviderSupportMatrixTest` fails the build if the labels here, there and in the README disagree, or if a type is marked Stable without a live test.

<!-- provider-maturity -->
| Provider type | Maturity | Tested against | Not yet verified |
|---|---|---|---|
| `openai-compatible` (also `openai`) | [Stable](#stable) | Contract suite against a stub; opt-in live tests for chat, streaming, error mapping, tool calling and embeddings against a real OpenAI-compatible server (a self-hosted LiteLLM proxy) | Live tests do not run in CI; batch API against a stub only |
| `openrouter` | [Beta](#beta) | Preset tests and the contract suite against a stub | The provider's real API |
| `mistral` | [Beta](#beta) | Preset tests and the contract suite against a stub | The provider's real API |
| `deepseek` | [Beta](#beta) | Preset tests and the contract suite against a stub | The provider's real API |
| `xai` | [Beta](#beta) | Preset tests and the contract suite against a stub | The provider's real API |
| `together` | [Beta](#beta) | Preset tests and the contract suite against a stub | The provider's real API |
| `groq` | [Beta](#beta) | Preset tests and the contract suite against a stub; the generic OpenAI-compatible live tests can be pointed at it | No recorded live run with the preset |
| `cohere` | [Beta](#beta) | Preset tests and the contract suite against a stub | The provider's real API |
| `gemini` | [Beta](#beta) | Contract suite against a stub; opt-in live test for tool calling, streamed and not, against the real Gemini API | Everything outside the tool-calling live test: embeddings, batch, attachments, reasoning, token counting |
| `vertex` (publisher `google`) | [Beta](#beta) | Contract suite and service-account token flow against stubs | Has never served a real request; anyone with an account can run the [live suite](live-verification.md#running-it) |
| `anthropic` | [Beta](#beta) | Contract and fidelity tests against a stub; one real Claude request recorded in the product demo | No live test in the repository |
| `vertex` (publisher `anthropic`) | [Beta](#beta) | Contract suite and service-account token flow against stubs | Has never served a real request; anyone with an account can run the [live suite](live-verification.md#running-it) |
| `bedrock` | [Beta](#beta) | Contract suite and event-stream decoding against a stub; SigV4 signer against AWS's published test vectors | Has never served a real request; anyone with an account can run the [live suite](live-verification.md#running-it) |
| `bedrock-converse` | [Beta](#beta) | Contract suite against a stub; SigV4 signer against AWS's published test vectors | Has never served a real request; anyone with an account can run the [live suite](live-verification.md#running-it) |
| `ollama` | [Stable](#stable) | Contract suite against a stub; the [live suite](live-verification.md#ollama-no-secrets) against a real Ollama server (`0.40.25`): chat, streaming, a tool call, error mapping, embeddings and usage, every night on the workflow's runner and run by hand on 2026-12-26 before the first scheduled run; opt-in live test for tool calling, streamed and not | Structured output (`format`) and inline images against a real server; any model other than the two small ones the nightly run pulls; GPU hosts |
| `azure-openai` | [Beta](#beta) | Contract suite and Entra ID token flows against stubs; added in 1.6.0 | Has never called a real Azure resource |
| `echo`, `mock` | [Stable](#stable) | `echo` answers in-process; `mock` is the stub provider behind every acceptance scenario | Nothing: neither calls an outside service |

## How a label changes

- **Beta to Stable:** the feature is exercised against the real service it talks to, with the run recorded in the repository, or it has gone a release without a behaviour change. The project has no AWS or Google Cloud account, so Bedrock and Vertex are tested against stubs only; anyone with an account can run the [live suite](live-verification.md#running-it).
- **Experimental to Beta:** the open accuracy or design question is closed. For the semantic cache that means meeting its hit-rate and false-hit targets on held-out data.
- A label is changed in the same pull request as the evidence, on this page, in the [provider support matrix](providers.md#provider-support-matrix) and in the README.

Found a label that overstates what you saw in practice? [Open an issue](https://github.com/Ashish-CodeJourney/aether-gateway/issues); that is exactly the report this page is for.
