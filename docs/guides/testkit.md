---
title: TestKit
description: "Test a Java AI application's LLM calls in-process: scripted mock providers, simulated outages, the real router, a JUnit 5 extension and fluent assertions."
sidebar:
  order: 13
  badge:
    text: Experimental
    variant: caution
---

`aether-testkit` tests the part of your application that talks to an LLM, without a network, an API key or a running gateway. You script what each provider answers, or how it fails, and the **production router** runs in-process on those scripts: the failover, retries, circuit breakers and timeout budget your tests see are the ones your application gets in production.

[Experimental](feature-status.md#experimental) · New and not yet released. The API may change in a minor release. Record and replay of real provider traffic (cassettes) and a Spring test slice are planned and not part of this version.

## A first test

```java
@AetherTest
class RefundAssistantTest {

    @Test
    void answersFromTheFallbackWhenThePrimaryIsDown(
            AetherTestGateway gateway, @AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies("Refund approved");

        String answer = gateway.chat("gpt-4o", "Can I get a refund?").text();

        assertThat(answer).isEqualTo("Refund approved");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
    }
}
```

`@AetherTest` gives every test its own gateway on two mock providers, `primary` and `fallback`. The primary answers 503, the router fails over, and the assertions check both the answer and the route it took.

## Adding the TestKit

The TestKit is released together with the [Spring Boot starter](../spring-boot-starter.md), under the same version and the same Java requirement. It is first published with the release after 1.6.0; until then, build it locally with `./gradlew publishToMavenLocal` in `aether-gateway/`.

```kotlin
dependencies {
    testImplementation("io.github.ashish-codejourney:aether-testkit:<version>")
}
```

```xml
<dependency>
    <groupId>io.github.ashish-codejourney</groupId>
    <artifactId>aether-testkit</artifactId>
    <version>${aether.version}</version>
    <scope>test</scope>
</dependency>
```

It brings the gateway core, the router and Resilience4j, and nothing else: no Spring, no HTTP client. JUnit and AssertJ are not pulled in either, so your build keeps its own versions; the `junit` package needs JUnit Jupiter and the `assertj` package needs AssertJ on your test classpath. It is built and tested against JUnit Jupiter 6.0 and AssertJ 3.26.

The classes are in `com.aether.gateway.testkit` (`MockLlm`, `AetherTestGateway`, `Reply`, `Failure`, `Streaming`, and `RequestMatchers` with the static `request()` and `anyRequest()`), with `@AetherTest` and `@AetherMock` in `com.aether.gateway.testkit.junit` and `AetherAssertions.assertThatAether` in `com.aether.gateway.testkit.assertj`. The [support assistant sample](../../examples/support-assistant/README.md) is a Spring Boot application tested with it, from a plain unit test to a full-context HTTP test.

Keep it in the test scope. It does not need the starter: an application that calls the gateway over HTTP can still use `MockLlm` and `AetherTestGateway` to test code written against the gateway's ports.

## Scripting a provider

A `MockLlm` is a provider adapter whose answers you write. Rules are checked in the order they were added and the first match wins.

```java
MockLlm llm = MockLlm.named("primary");

llm.when(request().lastUserMessageContains("refund")).thenReply("Refund approved");
llm.when(request().model("gpt-4o-mini").hasTool("lookup_order"))
        .thenToolCall("lookup_order", "{\"id\":42}");
llm.when(anyRequest())
        .thenFail(Failure.rateLimited())
        .thenReply(Reply.text("Second time lucky").usage(12, 4).finishReason("stop"));
```

- **Matchers** (`RequestMatchers.request()`): `model`, `lastUserMessageContains`, `lastUserMessageMatches`, `systemPromptContains`, `promptContains`, `promptMatches`, `hasTool`, and `matching(description, predicate)` for anything else. Regular expressions match anywhere in the text; anchor them with `^` and `$` to match all of it.
- **Sequences**: each `then...` adds a step. Calls go through the steps in order and the last step repeats.
- **Replies** (`Reply`): text, one or more tool calls, token usage, finish reason, the model name echoed back, latency (`after`) and how the reply is chunked when streamed. Usage defaults to an estimate of four characters per token.
- **Computed replies**: `thenAnswer(request -> Reply.text(...))`.
- **Shortcuts**: `alwaysReplies(...)` and `alwaysFails(...)` are `when(anyRequest())` rules.
- **Embeddings**: `embeds(dimensions)` returns deterministic vectors, `embedsWith(function)` your own, `embeddingsFail(failure)` an error.

A request that no rule matches is never answered with a default. It throws `UnmatchedRequestError`, an `AssertionError` that prints the request and every scripted rule:

```text
MockLlm "primary" received a chat request that no scripted rule matches.

Request:
  model: gpt-4o
  stream: false
  user: "What is the weather?"

Scripted rules, in order:
  1. when last user message contains "refund" -> reply "Refund approved"

Add a rule that matches this request, or a catch-all: when(anyRequest()).thenReply(...)
```

Each mock records what it received: `requests()`, `lastRequest()`, `callCount()`, `embeddingRequests()`.

## Simulating failures

A `Failure` produces the same outcome a real adapter produces for that failure, so the router reacts as it would in production. `RealAdapterParityTest` holds the mock to this against the real OpenAI-compatible adapter.

| Failure | Not streamed, or streamed before the first chunk | After a stream's first chunk |
|---|---|---|
| `rateLimited()` (429), `serverError()` (500), `serviceUnavailable()` (503), `status(408)`, `status(502)`, `status(504)`, `status(529)` and any other 5xx | `provider_error` with that status, fails over | cannot happen: a status arrives before the stream |
| `status(400)` and other 4xx | `provider_error` with that status, returned to the caller | cannot happen |
| `timeout(duration)` | `provider_timeout` (504), fails over | `provider_timeout` (504), ends the stream |
| `connectionReset()` | `provider_unreachable` (502), fails over | `provider_connection_lost` (502), ends the stream |
| `malformedResponse()` | `provider_invalid_response` (502), fails over | `provider_invalid_response` (502), ends the stream |

This is the gateway's [one failover rule](routing.md#which-failures-fail-over), the same for every provider type. A failure after the first chunk cannot fail over, so the caller gets the error, and it counts against the provider's circuit breaker.

Modifiers: `after(duration)` for latency before the failure, `retryable(true)` to mark a terminal status retryable the way an adapter does for a signal of its own provider, `message(text)`, and `retryAfter(duration)`. The gateway does not carry or honour `Retry-After` today ([#188](https://github.com/Ashish-CodeJourney/aether-gateway/issues/188)), so the last one only appears in the error message.

### Streams

```java
llm.alwaysReplies(Reply.text("one two three four").streamedAs(
        Streaming.byWord().delayBetweenChunks(Duration.ofSeconds(2))));
llm.streamsAs(Streaming.chunks(3).dropAfter(2));
llm.streamsAs(Streaming.chunkSize(8).failAfter(1, Failure.malformedResponse()));
```

`Streaming` controls chunking (`byWord`, `chunks(n)`, `chunkSize(characters)`), the delay between chunks, and a failure after N chunks: `dropAfter(n)` loses the connection, `failAfter(n, failure)` takes a timeout, reset or malformed chunk. Once a stream has started the router cannot fail over, so the caller sees the error, as in production.

### Time

Nothing in the TestKit sleeps. Latency, timeouts and chunk delays advance a `VirtualClock` shared by the gateway and its mocks, and the router's timeout budget and the circuit breakers read the same clock. A test of a 30 second timeout takes milliseconds. The timeout budget for one call, across every provider it tries, is 10 seconds unless `timeoutBudget(...)` sets another, as in the starter: a timeout longer than what is left of it uses the budget up, and no further provider is tried. Likewise, `gateway.clock().advance(...)` moves time forward to let an open circuit half-open.

The gateway's [limits on upstream calls](routing.md#timeouts) apply on that clock, with their default values. A reply scripted to take longer than two minutes, a stream whose first chunk comes later than that, or one with more than a minute between two chunks is a `provider_timeout`, as it would be in production, and so is an attempt that takes longer than what is left of `timeoutBudget` (five minutes unless you set it). A call that runs out of time ends as `504 provider_timeout`. One difference from production: the clock still advances by the mock's whole scripted latency, where a real gateway would have stopped waiting at the limit, so `duration()` of such a call reads longer than it would be. Per-route and per-provider limits cannot be set on the test gateway yet.

## The test gateway

`AetherTestGateway.of(primary, fallback)` routes every model name to those providers in that order. The builder gives more control:

```java
AetherTestGateway gateway = AetherTestGateway.builder()
        .providers(openai, anthropic, local)
        .route("smart", "anthropic", "openai")
        .maxRetriesPerProvider(1)
        .timeoutBudget(Duration.ofSeconds(10))
        .circuitBreaker(CircuitSettings.opensAfter(3).openFor(Duration.ofMinutes(1)))
        .price("anthropic", "smart", "3.00", "15.00")
        .monthlyTokenBudget(50_000)
        .build();
```

- `chat(model, message)` returns a `ChatResult`, `stream(model, message)` reads the stream to its end and returns a `StreamResult`, `embed(model, inputs...)` returns the embedding outcome.
- The gateway implements `ChatCompletionUseCase`, `ChatStreamUseCase` and `EmbeddingUseCase`, the ports the starter exposes, so code written against them can be handed the test gateway.
- `route(RouteConfig)` sets a different upstream model per provider. Once any route is declared, an unknown model is an `unknown_route`, as in the gateway.
- `openCircuit(provider)`, `closeCircuit(provider)` and `circuitState(provider, model)` control and read the breakers.

Defaults differ from production where that makes tests clearer: a provider is tried once (`maxRetriesPerProvider(0)`; the starter uses 1), retries do not wait, and a provider's breaker opens after two failures in a row (`CircuitSettings.forTests()`; `CircuitSettings.starterDefaults()` restores the starter's failure-rate window). A breaker is kept per provider and upstream model.

### The call log

Every call is recorded: `gateway.calls()`, `gateway.lastCall()`. A `GatewayCall` has the model, the attempts in order (provider, upstream model, `SERVED`, `FAILED_OVER` or `FAILED`, error type), the provider that served it, the error code, token usage, the duration on the virtual clock and, when a price is known, the estimated cost. `gateway.providerInteractions()` lists every exchange with a provider adapter, request and response included.

### Budgets and quotas

`monthlyTokenBudget(tokens)` rejects a call once the budget is used up, before any provider is tried, with the gateway server's own error: status 429, code `budget_exceeded`. `quota(QuotaPort)` plugs in any quota, and `TestQuota.rejecting("rps_exceeded")` rejects everything with a reason of your choice.

This is a simulation at the port level. In the gateway, quota is enforced by the HTTP server, not by the router or the starter, and against Redis. The TestKit applies the same check, reserve and settle sequence around the router with an in-memory ledger; it does not model rate windows, concurrency limits or team budgets.

## Assertions

`AetherAssertions.assertThatAether(gateway)` asserts on the most recent call; `forCall(n)` picks another.

| Assertion | Passes when |
|---|---|
| `succeeded()`, `failedWith(code)` | the call ended that way |
| `usedProvider(name)` | that provider's answer was returned |
| `attempted(names...)` | exactly those providers were tried, in order; a retry repeats the name |
| `failedOverFrom(a)`, `.to(b)` | an attempt on `a` failed and the router moved to another provider (`b`) |
| `skippedOpenCircuit(name)` | the provider was not called because its circuit was open |
| `madeNoProviderCalls()` | no provider was attempted, as when a quota rejects the call |
| `madeNoExternalProviderCalls()` | every adapter the gateway invoked, in any call, was a `MockLlm` |
| `completedWithin(duration)` | the call succeeded within that time on the virtual clock |
| `tokenUsage(prompt, completion)`, `totalTokens(n)`, `totalTokensAtMost(n)` | the serving provider reported that usage |
| `estimatedCostAtMost(usd)` | the estimated cost is known and no higher |
| `hasCallCount(n)` | the gateway handled that many calls |

`madeNoExternalProviderCalls()` is about this gateway: it fails if you registered an adapter that is not a `MockLlm` and the router reached it. It cannot see network calls made by code that does not go through the gateway.

Failures say what happened instead:

```text
Expected call #1 (chat gpt-4o) to be served by provider "primary", but it was served by "fallback".
Attempts:
  1. primary/gpt-4o -> failed over (provider_error)
  2. fallback/gpt-4o -> served
```

## JUnit 5

`@AetherTest` on a class, or on one test method to override the class, creates the gateway. `AetherTestGateway` and `@AetherMock("name") MockLlm` can be parameters of test, `@BeforeEach` and `@AfterEach` methods, or instance fields.

```java
@AetherTest(providers = {"openai", "anthropic", "local"}, maxRetriesPerProvider = 1)
class RoutingTest {

    AetherTestGateway gateway;
    @AetherMock("openai") MockLlm openai;
}
```

- **Fresh state per test.** Each test gets a new gateway, new mocks and a new clock, kept in that test's own JUnit store. The extension has no static or shared state, so tests are safe under `junit.jupiter.execution.parallel.enabled=true`.
- **Clean-up.** The gateway is closed after each test; using it afterwards throws.
- **Swallowed errors.** If a mock received a request no rule matched and the application caught the error, the test still fails when it ends.
- **Limits.** Constructor and `@BeforeAll` injection are refused, and so are fields under `@TestInstance(PER_CLASS)`, because the state belongs to one test. For routes, prices, quotas or circuit settings, build the gateway with its builder in the test.

Without JUnit 5, create the gateway with `AetherTestGateway.of(...)` or the builder and call `close()` yourself; nothing outside the `junit` package needs JUnit.

## What it does not do yet

- **Record and replay.** Cassettes of real provider traffic are planned ([#175](https://github.com/Ashish-CodeJourney/aether-gateway/issues/175)).
- **Spring test slice.** There is no auto-configuration that swaps the starter's router for the test gateway yet. Hand the gateway to your beans yourself, or declare it as a `@Primary` `@Bean` in a test configuration (without `@Primary` the starter's router is a second candidate, [#195](https://github.com/Ashish-CodeJourney/aether-gateway/issues/195)). To keep the application's own `routing.yaml` and the starter's router in a Spring test, put a `MockLlm` behind each provider with a `ProviderAdapterFactory` bean instead; the sample's [`MockProviders`](../../examples/support-assistant/src/test/java/com/example/support/MockProviders.java) shows how.
- **`routing.yaml`.** Routes are declared in code. Loading the application's own `routing.yaml` into the test gateway is planned.
- **Remote gateways.** The TestKit runs in-process only; it does not drive a deployed gateway.
- **Caching, guardrails and the HTTP layer** are not part of the test gateway, which is the router alone.
