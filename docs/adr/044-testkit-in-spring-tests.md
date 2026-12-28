---
title: "ADR-044: The TestKit in Spring tests, one annotation for each of two uses"
slug: docs/adr/testkit-in-spring-tests
sidebar:
  order: 44
---

## Status

Accepted. Builds on [ADR-034](034-pluggable-provider-adapter-factory.md)
(provider adapter factories), [ADR-035](035-testkit-in-process-testing-library.md)
(TestKit), [ADR-036](036-testkit-cassettes.md) (cassettes) and
[ADR-037](037-spring-ai-chat-model-on-aether-routing.md) (Spring AI).

## Context

Issue #176. A Spring Boot application on the starter could use the
TestKit only by wiring it in by hand. The sample application did it
twice: once with a `ProviderAdapterFactory` returning mocks, a reset
after each test and circuit breaker settings that kept breakers from
opening; once with a test gateway bean, which needed a second copy of
the routes and `@DirtiesContext`. A Spring AI application that does not
use Aether could not record its model calls at all.

The factory alone is not a sufficient seam. The starter passes over a
provider with no key or an unresolvable host before any adapter is
asked, its router runs on the wall clock, and its circuit breakers live
as long as the context.

## Decision

One published module, `aether-testkit-spring`, with two annotations that
do not depend on each other.

1. **`@AetherSpringTest` runs the application's own routing file on the
   test gateway.** The file is read by the starter's repository class,
   with stand-in adapters plugged in through `ProviderAdapterFactory`,
   without credentials or DNS. Its routes, retries, breaker, bulkhead,
   timeouts and prices build an `AetherTestGateway`, new for each test,
   on a virtual clock. The starter's `AetherRouter` bean is replaced by
   one that delegates to the gateway of the test that is running, so
   application beans that wrap the use cases still work.
2. **`@SpringAiCassettes` puts the cassette of ADR-036 in front of every
   `ChatModel` bean.** The provider's bean is still created, since its
   options are part of the request, with a stand-in for each API key
   property listed in the configuration metadata on the classpath. No
   provider is named in the code. The answer passes through the
   recorded form in a recording run too, so both runs see the same.
3. **`@AetherCassette` names a cassette for either.** Replay needs the
   annotation in the slice; it is not switched on by a file that happens
   to exist, because a test must not change its meaning when a file is
   deleted.
4. **Context customizers, not bean overriding.** They compare equal for
   equal use, so annotated classes share a context. State belongs to a
   test and is held by the context, never in a static field.
5. **Tests of one context take turns** through a JUnit resource lock
   derived from the merged context configuration. Tests of different
   contexts run in parallel. The lock is on the class: with locks on
   methods only, JUnit can start a nested class on a thread that waits
   inside another locked test, and then fails it.
6. **Starter and Spring AI are `compileOnly`.** The POM brings the
   TestKit and nothing else a user might not have; the build runs a
   test of each use on a classpath without the other's libraries.

Three additive seams elsewhere: `RoutingLoadOptions.withoutResolvingHosts()`,
limits and timeouts on `AetherTestGateway.Builder`, and
`AetherRouter.of(...)` with the starter's bean backing off for one.

## Alternatives considered

- **Mocks through the factory on the starter's own router.** No virtual
  clock, breakers shared between tests, and unset keys bypass the mocks.
- **`@DirtiesContext` or a context per test.** Correct, and too slow to
  be the default for a suite.
- **Calls told apart by thread**, so that one context could serve tests
  in parallel. Applications move calls to other threads; a call would
  then reach the wrong test without a sign.
- **Recording HTTP under Spring AI.** It would keep provider-specific
  fields, and would need a format per provider and an own redaction for
  each, against ADR-036.
- **Two modules.** Cleaner dependencies, one more coordinate to explain.
  Optional dependencies with a test for each classpath do the same.

## Consequences

- An application's fallback behaviour is tested in three lines on the
  routes it ships.
- Options that only one provider has are not in a cassette and do not
  take part in matching. The guide lists them.
- A failed live call of a Spring AI model cannot be recorded, because
  the provider's exception cannot be created again.
- A routing file with a type that is neither built in nor supplied by a
  factory bean fails the test, as it fails the application.
- The module follows Spring AI's `ChatModel` and Spring's test context
  API, and is Experimental until both uses have been tried outside this
  repository.
