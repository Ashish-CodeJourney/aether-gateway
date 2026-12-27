---
title: "ADR-035: TestKit, an in-process testing library"
slug: docs/adr/testkit-in-process-testing-library
sidebar:
  order: 35
---

## Context

Issue #174. A Java application that calls an LLM through Aether has no
good way to test that code. A real provider is slow, costs money and does
not fail on demand. A hand-written fake of `ChatCompletionUseCase` tests
the application but not the routing it relies on: whether a 503 fails
over, whether a 500 does, what an open circuit does to latency. Those
answers live in `ResilientRouter` and in how each adapter classifies an
error, and a fake that guesses them gives tests that pass for behaviour
production does not have.

The roadmap (`docs/roadmap/java-ai-platform.md`, sections 9 to 11) makes
a testing library the first capability of the Java platform direction.
This ADR records the decisions for its core. Record and replay (#175)
and a Spring test slice come later and are designed for, not built.

## Decision

1. **A separate published artifact, `aether-testkit`**, package root
   `com.aether.gateway.testkit`, in the same group as the starter and
   released with it under the same version. There is no separate version
   line: a TestKit release always matches the router it embeds.
2. **In-process only.** The harness (`AetherTestGateway`) builds the
   production `ResilientRouter` and `ResilientEmbeddingRouter` with real
   Resilience4j breakers and bulkheads on top of scripted providers
   (`MockLlm`). There is no mode that drives a remote gateway; the
   acceptance-test suite already does that over HTTP.
3. **The mock is a `ProviderAdapter`, and it fails the way real adapters
   fail.** `Failure` maps each simulated failure to the outcome the real
   OpenAI-compatible adapter produces (error code, HTTP status,
   retryable or not, and for streams the exception type).
   `RealAdapterParityTest` runs both against the same failures and
   compares them, so the mapping cannot drift silently. An unmatched
   request is an `AssertionError`, never a default answer.
4. **The core ports become a stable API.** TestKit's public API exposes
   `ProviderAdapter`, `ChatCompletionUseCase`, `ChatStreamUseCase`,
   `EmbeddingUseCase`, `QuotaPort`, `CostModelPort`,
   `ProviderAttemptObserver` and the domain types they carry
   (`ChatCompletionRequest`, `ProviderResponse`, `Usage`, `RouteConfig`,
   `EmbeddingOutcome` and the like). From the first release that
   contains TestKit these are held to the same compatibility standard as
   the starter's own API: no breaking change without a deprecation in a
   prior minor release. `aether-gateway-core` is therefore an `api`
   dependency of TestKit. The router stays internal: it is an
   `implementation` dependency and none of its types appear in TestKit's
   API. Everything else in `aether-gateway-core` that the ports do not
   reach stays internal.
5. **JUnit and AssertJ are `compileOnly`.** They do not appear in the
   published POM, so TestKit never decides which JUnit or AssertJ a
   consumer runs. Their use is confined to two packages,
   `testkit.junit` (`@AetherTest`, `@AetherMock`, `AetherExtension`) and
   `testkit.assertj` (`assertThatAether`); the rest of the library works
   with any test framework. An `api` dependency was rejected because it
   would pin or upgrade the consumer's test framework through a
   transitive dependency; an optional feature variant was rejected as
   more machinery than two packages need.
6. **TestKit never reaches production.** Three checks, each shown to
   fail on an offender:
   - the root build fails if any other module declares `aether-testkit`
     outside its test scope;
   - `StarterPublishedDependenciesTest` fails if the starter's published
     POM or resolved runtime classpath contains JUnit, AssertJ or
     TestKit;
   - `TestKitArchitectureTest` and `TestKitPublishedPomTest` fail if
     TestKit uses JUnit or AssertJ outside their packages, depends on a
     gateway module other than core and router, uses Spring, Reactor or
     a network client, or publishes any dependency beyond core, router
     and Resilience4j.
7. **Time is virtual.** Mock latency, the router's timeout budget and
   the breakers' open period all read one `VirtualClock`. To make that
   possible `ResilientRouter` and `ResilientEmbeddingRouter` gained a
   constructor overload taking a nanosecond clock (`LongSupplier`); the
   existing constructors delegate with `System::nanoTime`, so production
   wiring is unchanged.
8. **Per-test state, no statics.** The JUnit extension keeps one gateway
   per test in that test's `ExtensionContext` store and closes it
   afterwards. Injection that would outlive a test (constructors,
   `@BeforeAll`, fields under `PER_CLASS`) is refused with an
   explanation.
9. **Quota is simulated at the port.** In the gateway, quota is enforced
   by the HTTP controller, not the router. The harness reproduces that
   sequence (check and reserve, route, reconcile) around the router with
   any `QuotaPort`, and ships an in-memory `TestQuota`, because
   `gateway-quota` would bring Redis onto the test classpath.
10. **The interaction log is the future cassette model.** Each exchange
    with an adapter is recorded as a `ProviderInteraction` (request,
    response or chunks, error, latency) independent of how the mock
    produced it, so #175 can serialise and replay the same type.
    *Superseded by [ADR-036](036-testkit-cassettes.md) decision 2:*
    cassettes use a sibling type, `RecordedInteraction`, because
    `ProviderInteraction` carries a `Throwable`, a per-run id and the
    `simulated` flag, which do not belong in a file. The call log itself
    is unchanged.

## Consequences

- An application can test failover, retries, breaker behaviour, budgets
  and streaming against the real router in milliseconds, offline.
- A change to a core port is now a public API change. This is a real
  cost: before this ADR every `aether-gateway-*` module was internal.
- A change to how a real adapter classifies failures must be mirrored in
  `Failure`; `RealAdapterParityTest` fails until it is.
- Parity is checked against the OpenAI-compatible adapter only.
  Provider-specific classifications (Anthropic's 529, for example) are
  expressed by the test author with `Failure.status(529).retryable(true)`.
- Routes are declared in code. The seam for loading an application's
  `routing.yaml` (`HarnessRouting`) is in place and waits for the
  pluggable adapter factory (#170).
- The harness covers the router only: no cache, guardrails, prompt
  registry or HTTP layer, and no quota features beyond a token budget.
- TestKit is compiled and tested against JUnit Jupiter 6.0 and AssertJ
  3.26. Older JUnit 5 versions are expected to work, since only
  long-standing extension APIs are used, but are not tested.
- Like every published module it targets Java 21 (ADR-033); its tests
  are compiled for Java 21 and also run on a Java 21 runtime.
- The API is marked Experimental until cassettes and the Spring test
  slice have exercised it.
