---
title: FAQ
description: "Common questions: languages, providers, local models, lite vs full mode, keys, cost, streaming, and how Aether compares."
---

## Do I need Java or Spring to use it?

No. The gateway is a server you run as a container; your applications talk to it over HTTP in the OpenAI or Anthropic API format, so any language with an HTTP client or an OpenAI/Anthropic SDK can call it (Python, TypeScript, Go, Ruby, C#, curl). Java 25 and Spring Boot are only what the server is built with. The [Spring Boot starter](../spring-boot-starter.md) is an optional extra for JVM apps that want the routing in-process instead.

## Which Java versions are supported?

Two, depending on what you run. The gateway server (its jars, the Docker images and the `aether` CLI) needs Java 25, version 25.0.3 or newer because of [a timer bug in the first release](production.md#mode); the images bring their own, so this only matters when you run a jar yourself. The [Spring Boot starter](../spring-boot-starter.md) and the modules published with it to Maven Central run on Java 21 or newer with Spring Boot 4.1, in releases after 1.6.0. Releases up to 1.6.0 need Java 25. Java 17 is not supported. The reasoning is in [ADR-033](../adr/033-java-21-baseline-for-published-libraries.md).

## Which providers does it support?

OpenAI and any OpenAI-compatible API (vLLM, LiteLLM, TGI and others), presets for OpenRouter, Mistral, DeepSeek, xAI, Together, Groq and Cohere, Anthropic, Google Gemini, Vertex AI (Gemini and Anthropic models), AWS Bedrock (InvokeModel and Converse), Azure OpenAI and Ollama. What each one supports, and how mature each adapter is, is in the [provider matrix](providers.md).

## Which API do my clients speak?

Any of three: OpenAI Chat Completions (`/v1/chat/completions`), the OpenAI Responses API (`/v1/responses`) or the Anthropic Messages API (`/v1/messages`). The client's format and the provider's are independent: an Anthropic SDK can be served by Gemini and vice versa. See [API](api.md).

## What is `model` in a request?

A route alias from `routing.yaml`, such as `gpt` or `echo`, not the upstream model name. The route maps the alias to an ordered chain of provider and model pairs. Unknown aliases get `400 unknown_route`.

## Can I use a model running on my own machine or network?

Yes, once you allow-list its host. To prevent SSRF, the gateway by default refuses any provider whose base URL resolves to loopback (`localhost`, `127.0.0.1`), RFC 1918 (`10.x`, `172.16-31.x`, `192.168.x`), link-local or IPv6 unique-local addresses, at startup and on reload. That includes `host.docker.internal` and Docker Compose or Kubernetes service names. Set `AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS` to the hosts you run models on, for example `localhost`, `host.docker.internal`, `ollama` or `10.20.0.0/16`, and those are accepted; everything else is still refused. [Self-hosted models](providers.md#self-hosted-models-ollama-vllm-and-others) has Ollama and vLLM examples for Docker and Compose.

## Lite or full mode?

| | Lite (`:lite` image) | Full (Compose, Kubernetes) |
|---|---|---|
| Needs | One container | Postgres with pgvector, Redis 5 or newer |
| Replicas | One | Many |
| State | In memory, or one SQLite file with `AETHER_LITE_DATA_DIR` | Postgres and Redis |
| Cache | Exact match | Exact match and opt-in semantic |

Lite is for evaluation, local development and small single-replica deployments. Use full mode for anything you can't afford to lose. Details: [Lite mode](../design/lite-mode.md).

## Where do the provider keys go?

In the gateway's environment, never in `routing.yaml`: a provider entry names the variable (`apiKeyEnvVar: GROQ_API_KEY`), so the file is safe to commit. Alternatively store them encrypted through the admin API and reference them with `credentialsRef` ([stored provider credentials](security.md#stored-provider-credentials)). Clients only ever hold gateway keys (`aeth_...`).

## How do I create API keys?

With the admin API (`POST /admin/api-keys`), the [`aether` CLI](../cli.md) (`aether keys create`) or the operator console. Each key can carry rate, concurrency and monthly token limits. See [Admin API](admin-api.md).

## Does it work with streaming?

Yes, on all three client APIs. Failover works for a stream until its first chunk; cost and cache usage arrive in a final chunk ([streamed cost](api.md#cost-and-cache-usage-of-a-streamed-response)).

## How is cost calculated?

From the token usage the provider reports and the per-model prices in `cost-model.yaml`. A model with no price is served and flagged `X-Aether-Cost-Unpriced: true`. See [Cost](cost.md).

## Will caching return a stale or wrong answer?

Exact-match caching only returns a response for an identical request, per API key, within the route's `ttl`. Requests with tools or `temperature > 0.3` are not cached. Semantic (near-match) caching is opt-in per route and can be guarded by a [judge](caching.md#verified-semantic-cache).

## Does the gateway see my prompts?

Yes; it is a proxy. It runs on your infrastructure, so prompts never pass through a third party other than the provider you route to. The request log stores metadata only (tokens, cost, latency, status), and [PII redaction](security.md#pii-redaction) can strip personal data before it reaches a provider.

## How does it compare with LiteLLM or Portkey?

Those have broader provider coverage and larger communities. Aether is a smaller self-hosted gateway with failover, caching, quotas, PII redaction and cost tracking built in, and both OpenAI and Anthropic client APIs. The [comparison in the README](https://github.com/Ashish-CodeJourney/aether-gateway#how-it-compares) has the details.

## Can I test my application's LLM calls without provider keys?

Yes, on the JVM, with the TestKit: scripted providers that answer or fail as you say, and recordings of real answers replayed offline. The router in the test is the production one. It is [Experimental](feature-status.md#experimental) and not yet released. Start with the [quickstart](testkit-quickstart.md).

## Do I need to run the gateway to use the TestKit?

No. It runs in your test's JVM and does not drive a deployed gateway. A failover test needs your application to call the model through the [Spring Boot starter](../spring-boot-starter.md); a Spring AI application without Aether can [record and replay its model calls](testkit-spring.md#a-spring-ai-application-without-aether).

## Is it production ready?

Parts of it. The core request path (proxying, streaming, failover, the exact-match cache, quotas and cost) is [Stable](feature-status.md#stable): tested at every layer against real Postgres and Redis, and benchmarked. Most opt-in features, and every provider type except the OpenAI-compatible one, are [Beta](feature-status.md#beta): complete and tested, but against stub servers or emulators, since nothing in CI calls a live provider. [Feature status](feature-status.md) lists every label with its evidence. It ships a Helm chart and Kubernetes manifests with graceful drain, autoscaling and a PodDisruptionBudget; work through the [production checklist](production.md) before exposing it.

## Something isn't working

See [Troubleshooting](troubleshooting.md).
