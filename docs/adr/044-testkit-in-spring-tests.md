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
   application beans that wrap the use cases still work. The application's
   `RoutingPolicyRepository` is replaced too: the adapters it hands out
   refuse to be called, and the real one is created only for a recording.
   A second `AetherRouter` bean stops the context, because calls through
   it would reach real providers unseen. So does a Spring AI `ChatModel`
   or `EmbeddingModel` that is not Aether's, unless the test allows it;
   a recording is no exception, since only providers behind the cassette
   may be called.
   An HTTP client of the application's own cannot be seen from here; the
   guide says so.
2. **`@SpringAiCassettes` puts the cassette of ADR-036 in front of every
   `ChatModel` bean.** The provider's bean is still created, since its
   options are part of the request, with a stand-in for each API key
   property listed in the configuration metadata on the classpath. No
   provider is named in the code. A recording run gives the application
   the answer in its recorded form, masked values included, so both runs
   see the same. The provider's own message objects are kept for the
   recording and put back into the next request, so the provider is asked
   what production asks. An answer is known by being the very message, or
   by a mark in its metadata together with the same text and tool calls.
   Any other message, also one with an unknown mark or altered content,
   is sent as the application built it, and fails the recording only if
   it holds a placeholder. In the TestKit's own engine only
   the very message counts: a gateway message has no field for a mark
   that would not be sent. An answer of `AetherChatModel` therefore
   remembers its gateway message in a private field, and sends that
   object if it equals what would be sent anyway, so nothing changes on
   the wire or in a stored chat memory. A streamed one cannot: Spring AI
   puts the pieces together in a message of its own, and keeps only
   metadata, which an application would store and see.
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
`AetherRouter.of(...)` with the starter's bean backing off for one. The
last takes what `forgetFailures()` does, so that the application's router
forgets the failures of the running test.

What counts as a part of a secret is a rule, not a judgement: the whole
value from 6 characters, any run of 12 or more within one field, and
in the text of a provider's error any run of 6 or more; in any case, and
URL-encoded, JSON-escaped or in Base64. Masking and the final check of
the file use the same rule, and so do the messages of a failing test,
with 6. The check covers every field of the file by walking it, not by a
list. Shorter pieces stay, and the guide lists what is not found. Only
free text is rewritten, and inside JSON only the strings, so that a tool
is still called with JSON. A secret of 12 or more in a name or a number
refuses the file; a shorter one stays there, because an order number can
equal a PIN. Placeholders are never searched, and a recorded request is
not masked a second time on replay.

Which settings are secrets is decided by their names, by passwords in
addresses, and by what the routing file refers to. Names err both ways,
so `@AetherCassette` has `notSecret`, `alsoSecret` and, for texts,
`alsoSecretValues`. A name in `alsoSecret` that is not set stops the
recording, because a typing error would leave the secret in. A cassette
lists the names of the settings that were masked in it.

A recording is refused as a whole when a provider refused its key. This,
the rules above, the masked answers and the CI check live in the
TestKit's cassette engine, so that the two modules cannot differ.

## Alternatives considered

- **Unmasking on replay.** The values would have to be in the cassette.
- **Masking any run of 6 characters everywhere.** Ordinary words such as
  "password" are part of many secrets, and prompts would become unreadable.
- **Recognising an answer by how it looks**: the latest that looks the
  same, the one whose conversation is most like the request's, or the
  only one it could be. Each sent one customer's address into the
  conversation of another. Applications trim, tidy up and rewrite what
  they store, and a chat memory can bring an answer from another test.
- **Placeholders numbered over a whole session.** Tests may call in
  parallel, so the numbers would depend on timing. A request is numbered
  from its own text alone, after the placeholders already in it.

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
- A tool sees placeholders for personal data in a recording. A test that
  needs the values turns that masking off, never that of credentials.
- A chat memory that stores only text cannot record a conversation in
  which an answer was masked, unless the test turns that masking off.
- Host names are not checked for where they lead, so a routing file can
  pass a test and be refused in production.
- A failed live call of a Spring AI model cannot be recorded, because
  the provider's exception cannot be created again.
- A routing file with a type that is neither built in nor supplied by a
  factory bean fails the test, as it fails the application.
- The module follows Spring AI's `ChatModel` and Spring's test context
  API, and is Experimental until both uses have been tried outside this
  repository.
