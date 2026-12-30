---
title: TestKit
description: "Test a Java AI application's LLM calls in-process: scripted mock providers, simulated outages, record and replay of real provider traffic, the real router, a JUnit 5 extension and fluent assertions."
sidebar:
  order: 13
  badge:
    text: Experimental
    variant: caution
---

`aether-testkit` tests the part of your application that talks to an LLM, without a network, an API key or a running gateway. You script what each provider answers, or how it fails, or [replay what real providers answered](#record-and-replay), and the **production router** runs in-process on those answers: the failover, retries, circuit breakers and timeout budget your tests see are the ones your application gets in production.

[Experimental](feature-status.md#experimental) · New and not yet released. The API may change in a minor release. For Spring Boot tests, start with the [quickstart](testkit-quickstart.md) or see [TestKit in Spring tests](testkit-spring.md).

## A first test

```java
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.junit.AetherTest;
import org.junit.jupiter.api.Test;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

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
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static com.aether.gateway.testkit.RequestMatchers.request;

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
- **Replies** (`Reply`): text, one or more tool calls, token usage, finish reason, the model name reported back, latency (`after`) and how the reply is chunked when streamed. Usage defaults to an estimate of four characters per token.
- **Computed replies**: `thenAnswer(request -> Reply.text(...))`.
- **Reported model**: a mock reports the model name it was called with. A real provider often reports a dated one, so `reportsModel("gpt-5-mini-2025-08-07")` catches code that looks a price up by `response().model()`; prices are listed by the model called, which is `servedModel()` on `ChatResult`, `StreamResult` and `GatewayCall`.
- **Shortcuts**: `alwaysReplies(...)` and `alwaysFails(...)` are `when(anyRequest())` rules.
- **Embeddings**: `embeds(dimensions)` returns deterministic vectors, `embedsWith(function)` your own, `embeddingsFail(failure)` an error.
- **Missing parameters**: `ignores(RequestParameter.SEED)` stands for a provider that has no `seed`. `ignoredParameters()` on `ChatResult` and `StreamResult` then names it when a request sets one, and a [strict](../spring-boot-starter.md#parameters-a-provider-lacks) request passes the mock over. A mock supports everything unless told otherwise.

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
| `credentialsRefused()`, `status(401)`, `status(403)` | `provider_auth_failed` with that status, fails over without a second try | cannot happen |
| `errorInStream(status)` | as `status(...)` | as `status(...)`, ends the stream |
| `contentFiltered()`, `contentFiltered("violence")` | `content_filtered` (400), returned to the caller | `content_filtered` (400), ends the stream |
| `contentFiltered().reportingUsage(80, 40)` | As above; the call is charged those tokens | As above; the call is charged those tokens instead of the estimate |
| `status(400)` and other 4xx | `provider_error` with that status, returned to the caller | cannot happen |
| `timeout(duration)` | `provider_timeout` (504), fails over | `provider_timeout` (504), ends the stream |
| `connectionReset()` | `provider_unreachable` (502), fails over | `provider_connection_lost` (502), ends the stream |
| `malformedResponse()` | `provider_invalid_response` (502), fails over | `provider_invalid_response` (502), ends the stream |

This is the gateway's [one failover rule](routing.md#which-failures-fail-over), the same for every provider type. A failure after the first chunk cannot fail over, so the caller gets the error, and it counts against the provider's circuit breaker. A `403` and blocked content never count against it.

Modifiers: `after(duration)` for latency before the failure, `retryable(true)` to mark a terminal status retryable the way an adapter does for a signal of its own provider, `message(text)`, and `retryAfter(duration)` for the wait a provider asks for with its `Retry-After` header; `rateLimited(duration)` is short for `rateLimited().retryAfter(duration)`. The gateway [honours it](routing.md#when-a-provider-says-how-long-to-wait) as it does in production: the call moves on to the next provider at once, or waits that long on the [virtual clock](#time) if there is none, later calls try the others first until then, and the error of a call nobody could serve carries it.

```java
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;

import java.time.Duration;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;

MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.rateLimited(Duration.ofSeconds(7)));
AetherTestGateway gateway = AetherTestGateway.of(primary, MockLlm.named("fallback").alwaysReplies("hi"));

gateway.chat("gpt-4o", "hello");
assertThatAether(gateway).askedToWait("primary", Duration.ofSeconds(7)).usedProvider("fallback");

gateway.chat("gpt-4o", "again");                 // tries "fallback" first: waiting_retry_after
gateway.clock().advance(Duration.ofSeconds(7));  // now it may be called again
```

`builder().maxRetryAfterWait(duration)` sets the longest wait that is honoured, 10 seconds by default.

### Streams

```java
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.Streaming;

import java.time.Duration;

MockLlm slow = MockLlm.named("slow").alwaysReplies(Reply.text("one two three four")
        .streamedAs(Streaming.byWord().delayBetweenChunks(Duration.ofSeconds(2))));
MockLlm dropping = MockLlm.named("dropping").alwaysReplies("one two three four")
        .streamsAs(Streaming.chunks(3).dropAfter(2));
MockLlm garbling = MockLlm.named("garbling").alwaysReplies("one two three four")
        .streamsAs(Streaming.chunkSize(8).failAfter(1, Failure.malformedResponse()));
```

A streamed tool call arrives as real providers send it: a chunk with its id and function name, then its arguments in fragments that carry neither. Code that keeps only the last fragment fails here as it would in production. The arguments are cut as the text is, or 8 characters at a time with `byWord`; `wholeToolCalls()` sends each call in one chunk.

`Streaming` controls chunking (`byWord`, `chunks(n)`, `chunkSize(characters)`), the delay between chunks, and a failure after N chunks: `dropAfter(n)` loses the connection, `truncateAfter(n)` ends it without a finish reason, and `failAfter(n, failure)` takes any failure in the last column above. Once a stream has started the router cannot fail over, so the caller sees the error, as in production.

A stream is a call once it is subscribed to. Each subscription to the publisher `stream(request)` returns is a call of its own in `calls()`, with its own attempts and quota reservation; a stream nobody subscribes to is no call. With a [cassette](#record-and-replay), each subscription is a recording of its own, and a request that is not in the cassette, or cannot be recorded, fails when the stream is read. Read a stream before its test ends; later it fails with an `IllegalStateException`.

### Time

Nothing in the TestKit sleeps. Latency, timeouts and chunk delays advance a `VirtualClock` shared by the gateway and its mocks, and the router's timeout budget and the circuit breakers read the same clock. A test of a 30 second timeout takes milliseconds. The timeout budget for one call, across every provider it tries, is ten minutes, as in the starter, unless `timeoutBudget(...)` sets another. That 30 second timeout therefore fails over; under a budget of 10 seconds it uses the budget up, and no further provider is tried. Likewise, `gateway.clock().advance(...)` moves time forward to let an open circuit half-open.

The gateway's [limits on upstream calls](routing.md#timeouts) apply on that clock, with their default values. A reply scripted to take longer than five minutes, a stream whose first chunk comes later than that, or one with more than two minutes between two chunks is a `provider_timeout`, as it would be in production, and so is an attempt that takes longer than what is left of `timeoutBudget` (ten minutes unless you set it). A provider that times out is not tried again; the call moves on to the next one. A call that runs out of time ends as `504 provider_timeout`. One difference from production: the clock still advances by the mock's whole scripted latency, where a real gateway would have stopped waiting at the limit, so `duration()` of such a call reads longer than it would be. Per-route and per-provider limits cannot be set on the test gateway yet.

## The test gateway

`AetherTestGateway.of(primary, fallback)` routes every model name to those providers in that order. The builder gives more control:

```java
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.CircuitSettings;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;

import java.time.Duration;

MockLlm openai = MockLlm.named("openai").alwaysReplies("from openai");
MockLlm anthropic = MockLlm.named("anthropic").alwaysReplies(Reply.text("from anthropic").usage(1_000, 500));
MockLlm local = MockLlm.named("local").alwaysReplies("from local");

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
- `openCircuit(provider)`, `closeCircuit(provider)` and `circuitState(provider, model)` control and read the breakers. `closeCircuit` also forgets a wait the provider asked for, so the router calls it again.
- `forgetFailures()` closes every circuit and forgets every wait, for a gateway that several tests share, such as a bean in a Spring test. The mocks' scripts and requests, the call log, the quota and the clock stay. `@AetherTest` creates a gateway for each test and needs no such call.

The defaults are the starter's, except where another value makes a test faster or its outcome easier to predict:

| Setting | Test gateway | Starter | Why it differs, and how to change it |
|---|---|---|---|
| Timeout budget of one call | 10 minutes | 10 minutes | The same. Time is virtual, so a long budget costs a test nothing. `timeoutBudget(...)` |
| Limit on one attempt | 5 minutes | 5 minutes | The same |
| Retries per provider | 0 | 1 | One scripted failure is one call and a failover. `maxRetriesPerProvider(1)` for the starter's |
| Backoff before a retry | none | random, up to 60 ms before the first | No randomness in a test. Cannot be changed |
| Longest `Retry-After` wait honoured | 10 seconds on the virtual clock | 10 seconds | The same length: a provider that asks for a wait gets it, as in production. `maxRetryAfterWait(...)`; zero turns it off |
| Circuit opens | after 2 failures in a row | at 50% failures over the last 5 calls, once there were 3 | A failure rate can open on a mix of successes and failures. `circuitBreaker(CircuitSettings.starterDefaults())` for the starter's |
| Circuit stays open | 5 seconds on the virtual clock | 5 seconds | The same length; `gateway.clock().advance(...)` ends it at once |
| Calls that close it again | 1 | 2 | One good answer is enough. Part of `CircuitSettings` |

A breaker is kept per provider and upstream model. An application under test keeps its breakers, and the waits providers asked for, as long as its Spring context: [`AetherRouter.forgetFailures()`](../spring-boot-starter.md#resilience-and-timeouts) clears both between tests.

### The call log

Every call is recorded: `gateway.calls()`, `gateway.lastCall()`. A `GatewayCall` has the model, the attempts in order (provider, upstream model, `SERVED`, `FAILED_OVER` or `FAILED`, error type), the provider that served it and the upstream model it was called with (`servedModel()`), `upstreamAttempts()` and `failoverChain()` as [the gateway reports them](routing.md#attempt-counts) (`attempts()` also lists providers passed over), the error code, token usage, the duration on the virtual clock and, when a price is known, the estimated cost. `gateway.providerInteractions()` lists every exchange with a provider adapter, request and response included.

### Budgets and quotas

`monthlyTokenBudget(tokens)` rejects a call once the budget is used up, before any provider is tried, with the gateway server's own error: status 429, code `budget_exceeded`. `quota(QuotaPort)` plugs in any quota, and `TestQuota.rejecting("rps_exceeded")` rejects everything with a reason of your choice.

This is a simulation at the port level. In the gateway, quota is enforced by the HTTP server, not by the router or the starter, and against Redis. The TestKit applies the same check, reserve and settle sequence around the router with an in-memory ledger ([a stream given up before its first chunk costs nothing](api.md#requests-that-end-early), one given up later its estimate); it does not model rate windows, concurrency limits or team budgets.

## Assertions

`AetherAssertions.assertThatAether(gateway)` asserts on the most recent call; `forCall(n)` picks another.

| Assertion | Passes when |
|---|---|
| `succeeded()`, `failedWith(code)` | the call ended that way |
| `usedProvider(name)` | that provider's answer was returned |
| `attempted(names...)` | the router turned to exactly those providers, in order; a retry repeats the name, and a provider passed over (open circuit, full bulkhead, missing credentials, earlier wait) is listed although nothing was sent to it |
| `failedOverFrom(a)`, `.to(b)` | an attempt on `a` failed, or `a` was passed over, and the router moved to another provider: `b` is the one it turned to next or, if that one was passed over, the one it then called |
| `skippedOpenCircuit(name)` | the provider was not called because its circuit was open |
| `askedToWait(name, duration)` | the provider asked to be left alone for that long, or had that much left of an earlier wait |
| `madeNoProviderCalls()` | nothing was sent to any provider (`upstreamAttempts()` is 0), as when a quota rejects the call or every circuit is open |
| `madeNoExternalProviderCalls()` | every adapter the gateway invoked, in any call, was a `MockLlm` or a cassette in replay |
| `completedWithin(duration)` | the call succeeded within that time on the virtual clock |
| `tokenUsage(prompt, completion)`, `totalTokens(n)`, `totalTokensAtMost(n)` | the serving provider reported that usage |
| `estimatedCostAtMost(usd)` | the estimated cost is known and no higher |
| `hasCallCount(n)` | the gateway handled that many calls |

`madeNoExternalProviderCalls()` is about this gateway: it fails if you registered an adapter that is neither a `MockLlm` nor a replaying cassette, and the router reached it. It cannot see network calls made by code that does not go through the gateway.

`failedOverFrom(a).to(b)` says that the router moved on, not who answered or that any call was made: with the circuits of both `a` and `b` open, `failedOverFrom("a").to("b")` passes although no provider was called. To say who answered, add `usedProvider("b")`; to say that `a` was really called, check `gateway.lastCall().upstreamAttempts()` or `gateway.providerInteractions()`.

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
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.junit.AetherTest;
import org.junit.jupiter.api.Test;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;

@AetherTest(providers = {"openai", "anthropic", "local"}, maxRetriesPerProvider = 1)
class RoutingTest {

    AetherTestGateway gateway;
    @AetherMock("openai") MockLlm openai;
    @AetherMock("anthropic") MockLlm anthropic;

    @Test
    void aProviderIsTriedAgainBeforeTheNextOne() {
        openai.alwaysFails(Failure.serviceUnavailable());
        anthropic.alwaysReplies("Hello");

        gateway.chat("gpt-4o", "Hi");

        assertThatAether(gateway).attempted("openai", "openai", "anthropic");
    }
}
```

- **Fresh state per test.** Each test gets a new gateway, new mocks and a new clock, kept in that test's own JUnit store. The extension has no static or shared state, so tests are safe under `junit.jupiter.execution.parallel.enabled=true`.
- **Clean-up.** The gateway is closed after each test; using it afterwards throws.
- **Swallowed errors.** If a mock received a request no rule matched and the application caught the error, the test still fails when it ends. A test that sends one on purpose calls `gateway.expectUnmatchedRequests()`; it then fails if none came. That accepts every unmatched request of the test, not one: assert on `gateway.unmatchedRequests()` to be sure which came.
- **Limits.** Constructor and `@BeforeAll` injection are refused, and so are fields under `@TestInstance(PER_CLASS)`, because the state belongs to one test. Fields are injected after the `@AetherConfigure` methods ran.
- **Settings.** `@AetherTest` names the providers and the retries. A method marked `@AetherConfigure` sets anything else on the builder, for every test of the class, and keeps injection and clean-up:

```java
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherConfigure;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.junit.AetherTest;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;

@AetherTest
class TenSecondBudgetTest {

    AetherTestGateway gateway;
    @AetherMock("primary") MockLlm primary;
    @AetherMock("fallback") MockLlm fallback;

    @AetherConfigure
    void tenSecondsForEachCall(AetherTestGateway.Builder gateway) {
        gateway.timeoutBudget(Duration.ofSeconds(10)).route("support", "primary", "fallback");
    }

    @Test
    void aTimeoutThatUsesUpTheBudgetIsNotFailedOver() {
        primary.alwaysFails(Failure.timeout(Duration.ofSeconds(30)));
        fallback.alwaysReplies("never asked");

        gateway.chat("support", "Hi");

        assertThatAether(gateway).attempted("primary");
    }
}
```

It works with `@AetherReplay` too, except for the clock.

- **What it replaces.** A setting made there, such as the retries, replaces the annotation's. Providers are added to those the annotation names: a second one of the same name is an error, so to build a provider yourself, leave its name out of `@AetherTest(providers = ...)`.
- **Nested classes.** The enclosing class's method runs first, then the nested class's own. It also runs for a nested class with an `@AetherTest(providers = ...)` of its own, on that class's providers, so a route set in the enclosing class must name only providers the nested one has too.

A test that a question nobody scripted fails loudly:

```java
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.UnmatchedRequestError;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.junit.AetherTest;
import org.junit.jupiter.api.Test;

import static com.aether.gateway.testkit.RequestMatchers.request;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@AetherTest
class ExpectedUnmatchedRequestTest {

    @Test
    void aQuestionNobodyScriptedFailsLoudly(AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
        primary.when(request().lastUserMessageContains("refund")).thenReply("Refund approved");
        gateway.expectUnmatchedRequests();

        assertThatThrownBy(() -> gateway.chat("gpt-4o", "Do you deliver to Mars?"))
                .isInstanceOf(UnmatchedRequestError.class)
                .hasMessageContaining("Do you deliver to Mars?");
    }
}
```

Without JUnit 5, create the gateway with `AetherTestGateway.of(...)` or the builder and call `close()` yourself; nothing outside the `junit` package needs JUnit.

## Record and replay

A **cassette** is a JSON file of exchanges with real providers: each request the router sent to a provider and what came back, including streamed chunks, tool calls, token usage and errors. A test that replays a cassette sees real provider behaviour, runs offline and gives the same result every time. Mocks stay the better tool for outages and timeouts, which a real provider does not produce on demand.

```java
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.junit.AetherReplay;
import org.junit.jupiter.api.Test;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

@AetherReplay(live = LiveModels.class)
class OrderAssistantReplayTest {

    @Test
    void cancelsAnOrderOnTheFallbackWhenThePrimaryIsDown(AetherTestGateway gateway) {
        String answer = gateway.chat("gpt-4o", "Cancel order 42").text();

        assertThat(answer).isEqualTo("Order 42 is cancelled.");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
    }
}
```

`@AetherReplay` makes the gateway's providers answer from the test's cassette, here `src/test/resources/aether-cassettes/OrderAssistantReplayTest/cancelsAnOrderOnTheFallbackWhenThePrimaryIsDown.json`. The production router still runs. This cassette holds a 503 from `primary` and an answer from `fallback`, and the router fails over between them as it did when they were recorded.

- **Replay is the default, and replay never touches the network.** No adapter is called, the class named in `live` is not even instantiated, and no API key is needed. `madeNoExternalProviderCalls()` passes on a replaying gateway and fails on a recording one.
- **A test without a cassette fails.** The message gives the path it looked at and how to record.
- **One cassette per test.** The file is `<TestClass>/<method>.json`, and a nested class is `Outer.Inner`. `cassette` on a method names its cassette, on a class it names the directory, and `dir` moves the root. Each test has its own session, so tests can run in parallel.
- **Repeated and parameterized tests** have one cassette per invocation, numbered in the order JUnit runs them: `method-1.json`, `method-2.json`. A name you give gets the number too: `cassette = "colours"` becomes `colours-1.json`. In a parameterized class the class's number comes first: `method-2-1.json`. The number is a position, not the argument, so inserting an argument in the middle moves the later invocations to other cassettes; the mismatch diff shows it, and `record-missing` fills the gap after you rename the files.
- **Two test methods with the same name** in one class would share a cassette, so the extension refuses them until each names its own: `@AetherReplay(cassette = "...")` on the method.
- **The working directory does not matter for replay.** A cassette that is not found in the directory is read from the test classpath (`aether-cassettes/<name>.json` for the default directory), where the build copies it. An IDE that runs a module's tests from the project root therefore still finds it. A not-found message lists both places.
- **Provider names and retries** come from `@AetherTest` when the class has it too. `@AetherMock` cannot be combined with `@AetherReplay`: a provider answers from a mock or from a cassette, not both.
- **Inspecting the cassette.** Take a `CassetteSession` parameter: `unusedInteractions()` lists recordings the test never asked for, and `verifyAllInteractionsUsed()` fails if there are any.

The [support assistant sample](../../examples/support-assistant/README.md) has a replay test, `SupportReplayTest`, on the [Spring test slice](testkit-spring.md#replay-instead-of-scripts). A Spring AI application that does not use Aether can [record its own model](testkit-spring.md#a-spring-ai-application-without-aether). A Spring AI `ChatModel` replays a cassette today: see [Testing](spring-ai.md#testing) in the Spring AI guide.

### Recording

Recording is an explicit choice, made on the command line for one run. One that sends back an earlier answer with a masked value in it can be [refused](testkit-spring.md#when-a-recording-is-refused).

```bash
# Maven passes -D properties on to the tests
mvn test -Dtest=OrderAssistantReplayTest -Daether.testkit.mode=record

# Gradle does not, but it passes the environment on
AETHER_TESTKIT_MODE=record ./gradlew test --tests OrderAssistantReplayTest --rerun
```

A recording run calls the real providers, which `live` creates:

```java
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.anthropic.AnthropicAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import com.aether.gateway.testkit.junit.LiveProviders;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;
import java.util.Objects;

public class LiveModels implements LiveProviders {

    private final String openAiKey = Objects.requireNonNull(System.getenv("OPENAI_API_KEY"), "OPENAI_API_KEY is not set");
    private final String anthropicKey = Objects.requireNonNull(System.getenv("ANTHROPIC_API_KEY"), "ANTHROPIC_API_KEY is not set");

    @Override
    public ProviderAdapter create(String providerName) {
        return switch (providerName) {
            case "primary" -> new OpenAiCompatibleAdapter(
                    providerName, "https://api.openai.com/v1", openAiKey, RestClient.builder(), WebClient.builder());
            case "fallback" -> new AnthropicAdapter(
                    providerName, "https://api.anthropic.com/v1", anthropicKey, 1024, RestClient.builder(), WebClient.builder());
            default -> throw new IllegalArgumentException("No live provider named " + providerName);
        };
    }

    @Override
    public List<String> secrets() {
        return List.of(openAiKey, anthropicKey);
    }
}
```

Any `ProviderAdapter` can be recorded, whichever provider type it speaks to. The built-in adapters are in `aether-gateway-providers`, which the starter already brings; add it to the test scope otherwise. `secrets()` lists values that must never reach a cassette.

| Mode | What a test does |
|---|---|
| `replay` (default) | Answers from the cassette. Never calls a provider |
| `record` | Calls the real providers for every request and replaces the cassette |
| `record-missing` | Records if the test has no cassette yet, replays if it has one |

- **Where a recording goes.** Always to the directory, never to the classpath copy. A relative directory is resolved against the JVM's working directory, so each recording publishes a JUnit report entry with the absolute path it wrote: `Recorded cassette "OrderAssistantReplayTest/cancelsAnOrder" to /home/you/shop/src/test/resources/aether-cassettes/OrderAssistantReplayTest/cancelsAnOrder.json`. If that is not your module, set `aether.testkit.cassettes.dir` to an absolute path.
- **A cassette is written only when its test passes.** A failing test leaves the previous cassette as it was. The file is replaced in one step (written beside the target, then moved over it), so a parallel reader never sees half of one.
- **CI only replays.** When an environment variable a CI service sets is there (`CI`, `GITHUB_ACTIONS`, `GITLAB_CI`, `JENKINS_URL`, `TF_BUILD`, `BUILDKITE`, `CIRCLECI`, `TEAMCITY_VERSION`), `record` and a `record-missing` that would record are refused with an error. `-Daether.testkit.record-in-ci=true` or `AETHER_TESTKIT_RECORD_IN_CI=true` overrides that, for a scheduled job whose purpose is to refresh cassettes.
- **`mode` on the annotation** is what a test does when the command line says nothing. Leave it at `replay` in code you commit.
- **Model names.** Like `@AetherTest`, `@AetherReplay` sends a model name unchanged to every provider. When providers need different upstream model names, build the gateway with its builder and `route(...)`, as shown under [Without JUnit](#without-junit).
- **Read the diff before you commit.** A cassette holds the prompts your application sent and the answers it got. Masking, below, removes what it can recognise; it cannot know that a paragraph of text is confidential.

### How a request finds its recording

A request is answered by the first recording, not yet used, of the same operation (chat, stream or embedding) whose request is equal to it: model, messages, tool definitions, tool choice, temperature, max tokens, stop sequences, top-p, top-k, seed, penalties, logit bias, parallel tool calls, thinking budget and response format. Tool definitions and schemas are compared as JSON, so key order and whitespace do not matter.

- **The provider's name is not compared.** A cassette recorded through one provider type replays in a gateway configured with another, and survives renaming a provider. `matchProvider = true` compares it.
- **The model is the name the adapter was sent**, which is the name your application asked for unless a route maps it to another upstream model.
- **Repeats replay in recorded order.** If the same request was recorded three times, it is answered three times, in that order, and a fourth fails. A retry loop therefore replays the way it ran.
- **Loosening the match.** `ignore = {"temperature", "messages[0].content"}` leaves fields out of the comparison; `messages[*].content` means every message. With a `CassetteSession` of your own, `MatchRules.defaults().using((recorded, received) -> ...)` replaces the comparison for chat and stream requests.

A request that no recording matches fails the test. It is never answered with another recording:

```text
No recorded interaction in cassette "OrderAssistantReplayTest/cancelsAnOrderOnTheFallbackWhenThePrimaryIsDown" matches this chat request to provider "primary".

Closest is interaction #1, which differs in 2 fields:
  model
    recorded: "gpt-4o"
    received: "gpt-4o-mini"
  messages[0].content
    recorded: "Cancel order 42"
    received: "Cancel order 43"

The cassette holds 2 interactions, 0 of them replayed so far. Replay never calls a provider:
if the request changed on purpose, record the cassette again with -Daether.testkit.mode=record or AETHER_TESTKIT_MODE=record.
```

The error is an `AssertionError` (`CassetteMismatchError`). If the application catches it, the test still fails when it ends.

### What is masked

Masking happens while recording, before anything is written. A masked value becomes a placeholder such as `[EMAIL_1]` or `[SECRET_2]`, and within one interaction the same value always gets the same placeholder, so an answer that repeats an address from the prompt still reads correctly. A placeholder that is already in a request, because an earlier answer was masked, keeps its number to itself.

| Masked | How it is recognised |
|---|---|
| API keys and tokens | By shape: `sk-...`, `sk-ant-...`, AWS access key ids, GitHub tokens, JWTs, private key blocks, Google, Groq, xAI, Hugging Face and Slack keys, and whatever follows `Bearer` |
| Your own secrets | The values from `LiveProviders.secrets()`, `Redaction.secrets(...)` or `Redaction.secretOf(setting, value)`, of 6 characters or more, and parts of them: see [What of a secret is found](#what-of-a-secret-is-found) |
| Personal data | The gateway's own PII detector: email addresses, phone numbers, card numbers, IBANs, US social security numbers and IP addresses |
| Anything else you name | `Redaction.pattern("CUSTOMER", Pattern.compile("cust_\\d+"))` |

- **Where.** The free text of the request, the response, an error and each stream chunk: message contents, tool arguments and results, thinking, descriptions, attachments. Ids, roles, model, provider and tool names, finish reasons, field names and numbers are never rewritten. Placeholders already in a text are not searched. A value the provider streamed in pieces, such as an email address split across three chunks or a key inside a tool call's arguments, is found across the pieces.
- **JSON stays JSON.** In a text that is JSON, such as the arguments of a tool call or a structured answer, what is masked is masked inside its strings: `{"orderId":998877,"note":"pin [SECRET_1]"}`. If a text would still not be JSON afterwards, the recording fails.
- **Leaving fields out.** `excludeFields = {"response.id", "request.messages[*].attachments[*].data"}` on the annotation, or `Redaction.excludeFields(...)`. A text value becomes `[REDACTED]`; anything else is removed. An excluded request field takes no part in matching.
- **Headers are never stored.** A cassette holds the gateway's request and response types, which have no headers, so an `Authorization` header or an `x-api-key` cannot be recorded.
- **Replay masks too.** The request a test sends is masked the same way before it is compared, so a prompt with a real email address still finds its recording. The recorded request is compared as it is in the file, so a request written into a cassette by hand has to have its placeholders. The answer it gets is the masked one: `Refund approved for [EMAIL_1].`
- **Recording shows what replay will show.** With `@AetherReplay` a test gets the masked answer while it records too, so that its assertions and its next request, such as the result of a tool, are the same in both runs. A stream is passed on once it has ended. With a session of your own, ask for it: `CassetteSession.builder().answeringAsReplayed()`.
- **The provider gets its own words back, for the message object you were given.** Two customers' answers can look the same once they are masked, so nothing is ever put back because of how it looks. Send an earlier answer back as the `ChatMessage` you received, and the provider gets what it really said. A message your code built itself is sent exactly as you built it, and if it holds a placeholder the recording fails, because nobody can know whose value that was. A gateway message has no field to carry a hidden mark, so this also goes for a copy, for an answer read back from a database, and for one put together from the chunks of a stream. **The cost:** such an application can only record answers in which nothing was masked. Otherwise see [When a recording is refused](testkit-spring.md#when-a-recording-is-refused), or turn the masking of personal data off for that test and use data that belongs to nobody (`Redaction.withoutPii()`, or `maskPersonalData = false` in a [Spring test](testkit-spring.md)). Clear a history that tests share before each test: the answers of one recording are not known to another. Only assistant messages are checked: an answer quoted in a system or user message, or a tool result that repeats a masked argument, reaches the provider with the placeholder in it. After a stream you ended early, a Spring AI model is sent the part you were given, completed to the end of a masked value that had begun.
- **Choosing the personal data.** `Redaction.defaults().pii(PiiCategory.EMAIL)` masks only those kinds and `withoutPii()` none. Keys and configured secrets are masked regardless. Replay a cassette with the redaction it was recorded with.

#### What of a secret is found

- **The whole value**, if it has 6 characters or more. A shorter one would match ordinary words and is ignored.
- **Any run of 12 or more consecutive characters** of it within one field, not only its beginning or end.
- **In the text of a provider's error, any run of 6 or more**, because providers repeat part of a key they refuse.

Upper and lower case make no difference. A secret is also found URL-encoded, with JSON escapes, in Base64, and in the Base64 of `user:secret` after `Basic`. The pieces of a streamed field are searched as one text. Findings that overlap become one placeholder.

Masking rewrites text. It cannot rewrite a name or a number, so the finished cassette, every field of it, is searched once more before it is written. If a configured secret, a run of one as long as above, or key-shaped text is still there, the recording fails and no file is written:

```text
Cassette "OrderAssistantTest/callsTheApi" was not written: it would contain a secret that masking could not remove.
  line 18: text shaped like an API key or token
Masking rewrites text values. A secret in a name, such as that of a field, a tool or a model, or in a number stays where it is, so the recording is refused. Take the secret out of the request, or leave the field out with Redaction.excludeFields(...).
```

A real provider that refused its key, or access with it, stops the recording too: nothing is written, and the message names the provider. A failure you script on a `MockLlm` is recorded.

The message names the line and never repeats the secret. Personal data is masked but not checked for again; the check is for credentials.

#### What masking does not find

- Short pieces: a secret of fewer than 6 characters is ignored, and a run of fewer than 12 characters of a longer one stays. In the text of a provider's error a run of fewer than 6 stays, such as the last four characters a provider shows of a key.
- Names: they are never rewritten. A secret of 6 to 11 characters that is also the name of a tool or a model, a call id or a value of a schema's enum stays; one of 12 or more refuses the file. The name of a field inside a JSON text is masked for a secret of 12 or more and for personal data, and keeps a shorter secret.
- Numbers in JSON: they are never rewritten. A numeric secret of fewer than 12 characters stays where it is a JSON number, and so does personal data; a secret of 12 or more refuses the file.
- Other transformations: HTML entities, hexadecimal, a secret broken up by spaces or invisible characters, or written backwards.
- Pieces in different places: a run is searched within each field, joined across the chunks of one streamed field, and not across two messages.
- JSON inside other text, such as in a Markdown code block or a provider's error: it is masked as text, and may not be JSON afterwards.

Read a new cassette before you commit it.

### Without JUnit

`@AetherReplay` is a thin layer over `CassetteSession`, which needs no JUnit:

```java
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.cassette.CassetteMode;
import com.aether.gateway.testkit.cassette.CassetteSession;
import com.aether.gateway.testkit.cassette.CassetteStore;
import com.aether.gateway.testkit.cassette.MatchRules;
import com.aether.gateway.testkit.cassette.RecordingEnvironment;
import com.aether.gateway.testkit.cassette.Redaction;

import java.nio.file.Path;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

try (CassetteSession session = CassetteSession.builder()
        .store(CassetteStore.directory(Path.of("src/test/resources/aether-cassettes")))
        .name("OrderAssistantReplayTest/cancelsAnOrderOnTheFallbackWhenThePrimaryIsDown")
        .mode(RecordingEnvironment.system().mode(CassetteMode.REPLAY))
        .matching(MatchRules.defaults().ignoring("temperature", "maxTokens"))
        .redaction(Redaction.defaults().secrets(System.getenv("OPENAI_API_KEY")).excludeFields("response.id"))
        .open()) {
    AetherTestGateway gateway = AetherTestGateway.builder()
            .providers(session.provider("primary"), session.provider("fallback"))
            .route("gpt-4o", "primary", "fallback")
            .build();

    assertThat(gateway.chat("gpt-4o", "Cancel order 42").text()).isEqualTo("Order 42 is cancelled.");

    assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
    session.verifyAllInteractionsUsed();
}
```

- `session.provider(adapter)` wraps a real adapter: replay never invokes it, recording invokes it for every call. `session.provider("primary")` is replay-only, for a test that has no adapter at hand.
- `mode(...)` is `REPLAY` unless set. `RecordingEnvironment.system().mode(CassetteMode.REPLAY)` reads the command line as the annotation does.
- `close()` writes the cassette when recording; `discard()` closes without writing, for a test that failed.
- `CassetteStore.directory(path)` keeps cassettes as files and `CassetteStore.inMemory()` in memory. `CassetteStore` is an interface of three methods if they should live somewhere else.

A session can also record around a call that is not a provider adapter. Give it the request in the gateway's types and a function that makes the live call:

```java
import com.aether.gateway.core.domain.ProviderResponse;

ProviderResponse answer = session.chat("my-client", request, () -> callTheModel(request));
```

`stream(...)` and `embed(...)` do the same for the other two operations. In replay the function is never called.

**Timings** are not recorded by default, because they differ on every run and would turn each re-recording into a diff. `recordTimings()` stores how long each call and each stream chunk took. Replay is instant unless the session is given the gateway's clock, in which case the recorded time passes on it and a test can assert on latency and timeouts. The gateway's [limits on upstream calls](routing.md#timeouts) hold on that clock: a call recorded as slower than a limit replays as a `provider_timeout`. `@AetherReplay(timings = true)` does both. With a session of your own:

```java
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.VirtualClock;
import com.aether.gateway.testkit.cassette.CassetteSession;

VirtualClock clock = new VirtualClock();
CassetteSession session = CassetteSession.builder()
        .store(store)
        .name("orders/slow-stream")
        .replayTimings(clock)
        .open();
AetherTestGateway gateway = AetherTestGateway.builder().clock(clock).providers(session.provider("primary")).build();
```

### Settings

A system property wins over the environment variable. For the mode, both win over the annotation. With JUnit, a property can also be a JUnit configuration parameter, for example in `junit-platform.properties`.

| System property | Environment variable | Default | Meaning |
|---|---|---|---|
| `aether.testkit.mode` | `AETHER_TESTKIT_MODE` | `replay` | `replay`, `record` or `record-missing` |
| `aether.testkit.record-in-ci` | `AETHER_TESTKIT_RECORD_IN_CI` | `false` | `true` allows recording on a CI service |
| `aether.testkit.cassettes.dir` | `AETHER_TESTKIT_CASSETTES_DIR` | `src/test/resources/aether-cassettes` | The directory cassettes are kept in; `dir` on the annotation wins over it |

### Cassette format, version 2

The cassette of the first example, complete:

```json
{
  "version": 2,
  "format": "aether-cassette",
  "interactions": [
    {
      "provider": "primary",
      "operation": "chat",
      "request": {
        "model": "gpt-4o",
        "messages": [
          { "role": "user", "content": "Cancel order 42" }
        ]
      },
      "error": { "code": "provider_error", "message": "Provider primary returned HTTP 503", "status": 503, "retryable": true }
    },
    {
      "provider": "fallback",
      "operation": "chat",
      "request": {
        "model": "gpt-4o",
        "messages": [
          { "role": "user", "content": "Cancel order 42" }
        ]
      },
      "response": {
        "id": "msg_sample_3",
        "object": "chat.completion",
        "created": 1766700060,
        "model": "claude-sonnet-4-5",
        "choices": [
          {
            "index": 0,
            "message": { "role": "assistant", "content": "Order 42 is cancelled." },
            "finishReason": "stop"
          }
        ],
        "usage": { "promptTokens": 11, "completionTokens": 7, "totalTokens": 18 }
      }
    }
  ]
}
```

The file is meant to be read in a code review. Fields are always written in the same order, a field at its default is left out, and nothing in it changes between two recordings of the same exchange except what the provider itself returned.

| Field | Content |
|---|---|
| `version` | The format version, `2`. Always the first field |
| `format` | Always `aether-cassette` |
| `maskedSettings` | When there are any: the names of the settings, such as `cache.key`, whose values were masked while recording. Never a value; a part of a name that looks like a key, or holds a secret, is written as `[SECRET]` |
| `interactions` | The exchanges, in the order the requests were made |
| `interactions[].provider` | The name of the provider adapter that was called |
| `interactions[].operation` | `chat`, `stream` or `embedding` |
| `interactions[].request` | `model`, `messages`, then when set: `tools`, `toolChoice`, `temperature`, `maxTokens`, `stop`, `topP`, `topK`, `seed`, `frequencyPenalty`, `presencePenalty`, `logitBias`, `parallelToolCalls`, `thinking`, `responseFormat`. For an embedding: `model`, `inputs`, `dimensions` |
| `request.messages[]` | `role`, `content`, then when set: `toolCalls` (`id`, `type` unless it is `function`, `name`, `arguments`), `toolCallId`, `cacheControl`, `thinking`, `attachments` |
| `interactions[].ignoredParameters` | When there are any: the parameters the request set and the provider has no equivalent for, by their API names |
| `interactions[].response` | A completion: `id`, `object`, `created`, `model`, `choices` (`index`, `message`, `finishReason`), `usage`, then when set: `servedBy`, `attempts`, `failoverChain`. An embedding result: `model`, `data` (`index`, `vector`), `promptTokens`, then when set: `servedBy`, `servedModel`, `attempts`, `failoverChain` |
| `interactions[].error` | A failed chat or embedding, in place of `response`: `code`, `message`, `status`, `retryable`, then when set: `attempts`, `failoverChain` |
| `interactions[].chunks` | A stream's chunks in order: `id`, `index`, `content`, then when set: `last`, `toolCalls` (`index`, `id`, `name`, `arguments`), `finishReason`, `usage`, `thinking` |
| `interactions[].end` | How a stream ended: `completed`, `cancelled` by the caller before its last chunk, or `failed`, which adds an `error`: `code`, `message`, `status`, `retryable` for a provider's failure, `exception`, `message` for any other |
| `latencyMs`, `delaysMs` | Only with `recordTimings()` or `timings = true`: the time a call took, and the time before each chunk |

- **Provider-neutral.** These are the gateway's own domain types, not any provider's wire format. Nothing in a cassette says which API produced it.
- **Tool definitions, tool choice and response schemas** are written as JSON with sorted keys. A tool call's `arguments` stay a string, exactly as the provider produced them, because that is what the application receives.
- **Strict JSON.** The file is read as RFC 8259 JSON and nothing looser: no comments, trailing commas, unescaped control characters or repeated field names, nesting at most 200 deep. Every refusal names the line and column, for example `Field "status" at interactions[0].error (line 15, column 63) must be a number.` A character that cannot stand alone in UTF-8, such as half of an emoji a provider split across two chunks, is written as a `\uXXXX` escape.
- **Not stored:** HTTP headers, the wait a provider asked for (`Retry-After`), the tokens a failed call used and the provider's own code for the failure, whether the request was strict, the gateway's attribution and cache hints, ids or timestamps other than the ones in the provider's response.
- **Versions.** Version 2 added the penalties, `logitBias`, `parallelToolCalls`, `ignoredParameters` and `maskedSettings`; version 1 cassettes replay unchanged. A newer TestKit reads every older format version; an older TestKit refuses a newer one with a message naming both versions. A TestKit always writes its own version. A field the version does not define is refused too, not skipped: a cassette is either read completely or not at all. Any change to the format, including a new optional field, therefore gets a new version number ([ADR-036](../adr/036-testkit-cassettes.md)).

## What it does not do yet

- **Cassettes: not yet proven against a real provider.** The project's tests record through real adapters against stub servers; no cassette has been recorded against a real provider API. [Live verification](live-verification.md) of the adapters is separate.
- **Cassettes: no restoring of masked values.** Replay answers with the placeholders that were recorded, not with the original text.
- **Cassettes: token counting and batches are not recorded.** Chat, streaming and embedding calls are.
- **`routing.yaml` outside Spring.** Routes are declared in code. A Spring Boot test runs on the application's own file with [`@AetherSpringTest`](testkit-spring.md).
- **Remote gateways.** The TestKit runs in-process only; it does not drive a deployed gateway.
- **Caching, guardrails and the HTTP layer** are not part of the test gateway, which is the router alone.
