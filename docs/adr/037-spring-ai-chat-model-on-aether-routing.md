---
title: "ADR-037: aether-spring-ai, a Spring AI ChatModel on Aether's routing"
slug: docs/adr/spring-ai-chat-model-on-aether-routing
sidebar:
  order: 37
---

## Status

Accepted. Supersedes
[ADR-007](007-spring-ai-scope-embeddings-only.md) in part: the gateway's
proxy path, its provider adapters and the starter still do not use
Spring AI, but Aether now offers a `ChatModel` in an artifact of its own.

## Context

Issue #191. A Spring Boot application that talks to an LLM is usually
written against Spring AI: `ChatClient`, advisors, tool callbacks,
structured output. To get Aether's failover, retries and circuit
breakers such an application had to drop that API and call the starter's
`ChatCompletionUseCase` with Aether's own request types. That is a
rewrite, and it is the reason given most often for not adopting the
starter.

ADR-007 ruled a `ChatModel` out. Its argument was about the proxy path:
Spring AI normalises a request to its own model and drops what it does
not model, and a gateway must pass through what a client sent. That
argument still holds where it was made. It does not hold for an
application that has already chosen Spring AI's model as its API: there
is no client wire format to preserve, only a `Prompt`. What remains of
the concern is that nothing should be lost *silently* on the way from a
`Prompt` to a provider, and that is a property this module can have.

The roadmap (`docs/roadmap/java-ai-platform.md`) puts this integration
directly after the TestKit.

## Decision

1. **A separate, optional published artifact, `aether-spring-ai`**,
   package `com.aether.gateway.springai`, in the starter's group and
   released with it under the same version. The starter itself stays
   free of Spring AI: `StarterArchitectureTest` forbids the packages, and
   `StarterPublishedDependenciesTest` fails if Spring AI or this module
   appears among the starter's declared dependencies or anywhere on its
   resolved runtime classpath.
2. **It depends on `aether-gateway-core`, not on the starter.** The
   models need three ports (`ChatCompletionUseCase`, `ChatStreamUseCase`,
   `EmbeddingUseCase`) and the domain types they carry, which ADR-035
   already made a stable API. Depending on the starter instead would add
   the router, every provider adapter, the cache and the quota modules to
   the POM for no code that uses them, and would tie the models to one
   way of obtaining the ports. On the core alone the same model runs on
   the starter's beans, on the TestKit's `AetherTestGateway`, or on any
   other implementation of the ports. An application adds the starter
   next to this module; the auto-configuration is ordered after the
   starter's by name.
3. **Of Spring AI it brings the model API and nothing that decides for
   the application**: `spring-ai-model` (`ChatModel`, `EmbeddingModel`,
   messages, options, tool definitions, observations) and
   `spring-ai-retry` (the `TransientAiException` and
   `NonTransientAiException` types callers catch). No provider starter,
   no `ChatClient`, no Spring AI auto-configuration. Spring Boot's
   auto-configure module is `compileOnly`: the models are plain classes
   with builders, and only `AetherSpringAiAutoConfiguration` and its
   properties record use Spring Boot. `AetherSpringAiPublishedPomTest`
   pins the published dependency list, and
   `AetherSpringAiArchitectureTest` the rest.
4. **Spring AI 2.0.x**, the line built on Spring Framework 7.0 and for
   Spring Boot 4.1, which is what the starter needs. The 1.x line is for
   Spring Boot 3 and cannot share a classpath with the starter. The
   build stays on 2.0.0: 2.0.4 moves the ONNX embedding tokenizer's
   native library from a glibc 2.25 floor to 2.34, which is not
   acceptable for a patch bump.
5. **The model name is an Aether route alias.** The module has no code
   for any provider type and may not depend on one: what a route's
   providers are is `routing.yaml`'s business, and every type is served
   the same way.
6. **Refuse, do not drop.** An option or a piece of content that
   Aether's provider-neutral request cannot carry
   (`frequencyPenalty`, `presencePenalty`, media that is neither an image
   nor a PDF, media on an assistant message, a call with no model) is an
   `IllegalArgumentException` before any provider is called. This is the
   answer to ADR-007's objection: the mapping is lossy only where the
   guide says so, and never quietly for something the caller set.

   *Update 2026-12-28:* the provider-neutral request now carries both
   penalties, so they are mapped. An option the serving provider has no
   equivalent for is named in the response metadata, or refused when the
   call is strict
   ([ADR-041](041-request-parameters-forwarded-or-reported.md)).
7. **Options.** `AetherChatOptions` implements Spring AI's
   `ToolCallingChatOptions` and `StructuredOutputChatOptions` and adds
   what Aether carries beyond them (seed, tool choice, response format).
   A prompt without options uses the model's defaults; a prompt with
   `AetherChatOptions` is used as given, with only a missing model taken
   from the defaults; options of any other type are laid over the
   defaults, which is also what `ChatClient` does before it calls.
8. **Tools are executed by Spring AI, not by the model.** Tool
   definitions go to the provider in the OpenAI function format every
   Aether adapter already translates. Tool calls come back on the
   `AssistantMessage`, and Spring AI's own loop (`ChatClient`'s tool
   calling advisor) runs them and sends the results, each of which is a
   new routed call that can fail over on its own.
9. **Streaming is incremental and cancellable.** Each provider chunk is
   emitted when it arrives; nothing is sent before subscription;
   cancelling the subscription cancels the provider call. Tool calls are
   the exception: providers stream them as fragments, Spring AI's
   aggregator does not merge fragments, so the module assembles them and
   emits each call whole with the last chunk.
10. **Failures are Spring AI's exception types and keep Aether's
    detail.** `AetherTransientAiException` and
    `AetherNonTransientAiException` extend Spring AI's two types and
    implement `AetherFailure`, which gives the `ProviderError` (code,
    status, failover chain). Transient is exactly what the router's own
    failover rule (`FailureClassifier.failsOver`, issue #187) calls
    retryable: 408, 429, any 5xx, and a failure an adapter marked as
    transient, which covers `no_healthy_provider` and a stream lost
    midway. Any other 4xx is non-transient. One exception is decided by
    error code, because the status cannot tell it apart from a rate
    limit: a 429 the gateway issues for something a retry cannot change
    (`budget_exceeded`, `customer_budget_exceeded`,
    `session_budget_exceeded`, `run_budget_exceeded`,
    `session_turn_limit`, `run_step_limit`, `tool_loop_detected`) is
    non-transient, so Spring AI's retry does not spend attempts on a
    spent budget. A provider's own 429 and the gateway's `rps_exceeded`
    and `concurrency_exceeded` stay transient. The
    cause of a streamed failure is the original
    `ProviderStreamException`. The model adds no retry of its own: by the
    time it throws, the router has retried and failed over.
11. **Spring AI's observations.** Both models report Spring AI's
    `gen_ai.client.operation` observation to an `ObservationRegistry`,
    with `aether` as the system and the route as the request model, so
    existing Spring AI dashboards show Aether calls. The provider that
    answered is in the response metadata, not in the observation: it
    changes per call and Spring AI's convention has no field for it.
12. **Auto-configuration.** Active when Spring AI's `ChatModel` class is
    present; each model is registered when beans of its ports exist and
    the application has not defined that model itself. Spring AI's own
    selectors, `spring.ai.model.chat` and `spring.ai.model.embedding`,
    turn a model off when they name anything but `aether`. Defaults bind
    from `aether.spring-ai.*`.

## Consequences

- An application keeps its Spring AI code and gets routing by changing a
  dependency and naming a route as the model.
- The module's API is new public surface, labelled Experimental until it
  has been through a release.
- Spring AI's minor version is now something a release has to state: the
  module is built and tested against one 2.0.x version and inherits
  Spring AI's compatibility between minor versions, which has so far
  included breaking changes.
- What Spring AI's model has no place for is not reachable through this
  module: provider reasoning ("thinking") settings and blocks, prompt
  cache markers, and audio. An application that needs them calls the
  ports directly, which stay available next to the `ChatModel`.
- A streamed response has no model name, because Aether's stream chunks
  carry none.
- The cache, quota, guardrail and cost composition the gateway does in
  its HTTP layer is not applied, exactly as for the starter's own beans.
- A Spring test slice (#176) has two seams to choose from, both
  exercised by this module's tests: a `ProviderAdapterFactory` bean
  (ADR-034) that returns a `MockLlm` for a provider type named in the
  test's `routing.yaml`, which keeps the starter's real router and
  resolution; or an `AetherTestGateway` bean, which supplies all three
  ports and makes the starter unnecessary in the test.
