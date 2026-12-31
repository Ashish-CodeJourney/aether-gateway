---
title: Introduction
description: "What Aether Gateway is: a self-hosted, OpenAI-compatible LLM gateway for Java teams. What it does, which providers it fronts, and when to use it or not."
sidebar:
  order: 1
---

**The LLM gateway for Java teams.** Self-hosted, OpenAI-compatible and MIT licensed. Any language can call it over HTTP, and Spring Boot applications can also embed it with the starter.

Your code sends OpenAI- or Anthropic-format requests to one endpoint; the gateway routes each one to a provider, fails over when that provider is down, and adds caching, quotas, PII redaction and per-request cost on the way.

- **Any language can use it.** Clients talk to it over HTTP with the OpenAI or Anthropic SDK they already have, or plain `curl`. The server runs on the JVM (Java 25, Spring Boot 4.1); your applications don't need to.
- **Java teams get more.** The gateway is a Spring Boot application you can read, debug, extend and operate with tooling you already know, and the [Spring Boot starter](spring-boot-starter.md) runs its routing and failover inside your own application, on Java 21 or newer.

## What it does

- **One endpoint, three client APIs:** OpenAI Chat Completions, the OpenAI Responses API and the Anthropic Messages API, with streaming, tools, images and structured output ([API](guides/api.md)).
- **Routing and failover:** each model alias maps to an ordered chain of providers, with circuit breakers, retries and bulkheads ([Routing](guides/routing.md)).
- **Caching:** exact-match by default, opt-in semantic matching with a verifying judge ([Caching](guides/caching.md)).
- **Quotas and keys:** per-key rate, concurrency and monthly token limits, IP allowlists, spend anomaly alerts ([Security](guides/security.md)).
- **Cost on every response:** `X-Aether-Cost-USD` and related headers, budgets, signed receipts ([Cost](guides/cost.md)).
- **Governance and agents:** PII redaction, policy rules, tool-result screening, an MCP gateway, session and run budgets ([Agents](guides/agents.md)).
- **Operations:** a prompt registry, Prometheus metrics and a Grafana dashboard, OpenTelemetry traces, an admin API, CLI and console.
- **Testing (Experimental, new in 1.7.0):** test a Java application's LLM calls with scripted providers and recorded answers, with no key and no network ([quickstart](guides/testkit-quickstart.md)).

These are not all equally proven. Every feature and provider type is labelled [Stable](guides/feature-status.md#stable), [Beta](guides/feature-status.md#beta) or [Experimental](guides/feature-status.md#experimental); [Feature status](guides/feature-status.md) shows what each label was tested against.

## Providers

OpenAI and any OpenAI-compatible API (vLLM, LiteLLM, TGI and others), with presets for OpenRouter, Mistral, DeepSeek, xAI, Together, Groq and Cohere; Anthropic; Google Gemini; Vertex AI (Gemini and Anthropic models); AWS Bedrock (InvokeModel and Converse); Azure OpenAI; and Ollama. Feature support and maturity per provider are in the [provider matrix](guides/providers.md).

## When to use it

- Your team runs Java or Spring Boot and wants a gateway it can read, extend and operate itself.
- You call more than one LLM provider, or want to be able to switch without changing application code.
- You need failover when a provider is down or rate limiting you.
- You want spend limits, cost per request and a request log across teams or customers.
- You must self-host: prompts, keys and logs stay on your infrastructure.

## When not to use it

- You call one provider from one application and need none of the above; the provider's SDK is simpler.
- You need the widest provider coverage or a hosted service; LiteLLM and Portkey cover more providers, and Portkey offers a managed option.

## Where to go next

- [Getting started](getting-started.md): a request through the gateway in five minutes, with Docker only.
- [Test your LLM code](guides/testkit-quickstart.md): a failover test for a Spring Boot application, with no provider key.
- [Integrations](integrations/index.md): LangChain, LlamaIndex, the Vercel AI SDK, the Anthropic SDK, coding agents.
- [Deploying](guides/deploying.md) and the [production checklist](guides/production.md).
- [Feature status](guides/feature-status.md): which features and providers are Stable, Beta or Experimental, and why.
- [FAQ](guides/faq.md) and [Troubleshooting](guides/troubleshooting.md).
- [Configuration reference](configuration.md): every environment variable, with its default.

Aether Gateway is MIT licensed. Contributions are welcome; see [CONTRIBUTING.md](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/CONTRIBUTING.md).
