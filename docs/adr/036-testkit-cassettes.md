---
title: "ADR-036: TestKit cassettes, record and replay of provider traffic"
slug: docs/adr/testkit-cassettes
sidebar:
  order: 36
---

## Context

Issue #175. ADR-035 gave Java applications scripted mock providers. A
mock answers what the test author wrote, which is right for outages and
wrong for "does my prompt still produce a tool call": there the test
needs what a real provider answered. Calling the provider in every test
run is slow, costs money, needs a key on every machine and gives a
different answer each time.

Record and replay solves that: call the provider once, keep the
exchange in a file (a cassette), and answer from the file afterwards.
The roadmap (`docs/roadmap/java-ai-platform.md`, increments 2.6 to 2.9)
puts it next after the TestKit core. A cassette file is committed to
other people's repositories and outlives the TestKit version that wrote
it, so its format, what it may contain and when it may be written are
decisions that are expensive to change later.

## Decision

1. **A cassette holds the gateway's domain types, not a provider's wire
   format.** An interaction is the `ChatCompletionRequest` or
   `EmbeddingRequest` an adapter was given and the `ProviderResponse`,
   stream chunks or `EmbeddingOutcome` it returned. Recording therefore
   sits at the `ProviderAdapter` port, wraps any adapter of any provider
   type, and a cassette recorded through one type replays in a gateway
   configured with another. Recording HTTP instead was rejected: the
   file would be tied to one provider's API, would carry headers, and
   replay would need each adapter's HTTP client redirected.
2. **A sibling type, not `ProviderInteraction`.** ADR-035 decision 10
   expected #175 to serialise the call log's `ProviderInteraction`. That
   type carries a `Throwable`, a per-run id and the `simulated` flag,
   none of which can or should go into a file, and it has no place for
   how a stream ended. The cassette element is `RecordedInteraction`
   (sealed: `Chat`, `Stream`, `Embedding`) with the same request and
   response types. The call log is unchanged and still lists replayed
   exchanges.
3. **Format version 1 is JSON written for code review.** `version` is
   the first field. Field order is fixed, a field at its default is
   omitted, output is pretty-printed with small objects on one line, and
   nothing varies between two recordings of the same exchange except
   what the provider returned. No recording timestamp, no ids of our
   own. Tool definitions, tool choice and response schemas, which the
   gateway carries as opaque JSON text, are embedded as JSON with sorted
   keys; a tool call's arguments stay a string because the application
   receives them byte for byte. Timings are stored only on request.
4. **Compatibility rule.** A newer TestKit reads every older format
   version; an older TestKit refuses a newer one with a message naming
   both versions. A TestKit always writes its own version. The first
   half is held by a frozen fixture: a version 1 cassette using every
   version 1 field (`aether-cassettes/frozen/v1-every-field.json`),
   whose checksum is pinned and which `CassetteFormatCompatibilityTest`
   reads and replays with the current code. A later format version adds
   a frozen file of its own and never edits an old one. Within a known version
   reading is strict: an unknown field, a missing required field or a
   wrong type is an error, never skipped. Consequently any change to the
   format, including a new optional field, increments the version, and
   the reader keeps a decoder per version. Lenient reading (ignore what
   you do not know) was rejected: an older TestKit would silently drop a
   field a newer one recorded and replay a different exchange than was
   committed.

   *Update 2026-12-28:* format version 2
   ([ADR-041](041-request-parameters-forwarded-or-reported.md)) adds the
   penalties, `logitBias` and `parallelToolCalls` to a request and
   `ignoredParameters` to an interaction, with a frozen file of its own.
5. **No JSON library.** The codec is a small strict JSON reader and a
   deterministic writer inside the cassette package. The published POM
   is unchanged (core, router, Resilience4j; `TestKitPublishedPomTest`).
   `gateway-core` has no JSON dependency by rule, and the router's
   Jackson 3 is an `implementation` detail; depending on it would make
   Jackson's version part of every consumer's test classpath contract
   and its default formatting part of the file format. The cost is about
   500 lines we own. Because that reader is a trust boundary (a cassette
   may be written or edited by anyone), it is held to RFC 8259 by a
   conformance test: every escape and surrogate, numbers kept exactly as
   written, no repeated field, no trailing content, nesting limited to
   200 levels, every truncation and 20,000 random damages of a cassette
   refused with a `CassetteFormatException` naming line and column, and
   500 generated documents written, read and written again to the same
   bytes.
6. **Replay is the default and cannot reach the network.** A replaying
   `CassetteLlm` never invokes the adapter it stands in for; a
   replay-only provider can be created from a name alone. Replay does
   not depend on the JVM's working directory either: a cassette missing
   from a directory inside a `resources` folder is read from its
   classpath counterpart, while recording always writes to the directory
   and reports the absolute path. A request with
   no matching recording raises `CassetteMismatchError`, an
   `AssertionError` like the mock's unmatched request, with a field-level
   diff against the closest recording. It is never answered with another
   recording. A missing cassette is an error, not a reason to record.
7. **Matching is exact and ordered.** A request matches a recording of
   the same operation whose request is equal field by field after
   ignored fields are removed; embedded JSON is compared as JSON. The
   provider name is not compared unless asked, which is what makes
   decision 1's portability real. Among matches the first unused
   recording in recorded order answers, so repeats replay as they ran
   and one more request than was recorded fails. Fields can be ignored
   by path and the comparison replaced by a predicate.
8. **Recording is opt-in, per run.** The mode comes from
   `aether.testkit.mode` / `AETHER_TESTKIT_MODE` or the annotation and
   defaults to replay. When the `CI` environment variable is set,
   recording is refused unless `aether.testkit.record-in-ci` /
   `AETHER_TESTKIT_RECORD_IN_CI` is `true`: a pipeline that quietly
   records would turn a missing cassette into a paid call and a green
   build. With JUnit a cassette is written only if its test passed, and
   always as a whole (temporary file, then an atomic move).
9. **Masking on record, with a guard that fails closed.** Before a
   cassette is written every text value is masked: key-shaped strings,
   configured secret values, and personal data found by the gateway's
   own `PiiDetector`, each replaced by a numbered placeholder that is
   stable within an interaction. Text a provider streamed in pieces is
   masked across the pieces. Named fields can be left out. Headers
   cannot be recorded at all, since the domain types have none. Masking
   cannot rewrite a JSON field name or a number, so the finished file is
   then searched for configured secrets and key shapes, and if one is
   found the recording fails and nothing is written. (Since narrowed to
   free text and widened to parts of a secret: see
   [ADR-044](044-testkit-in-spring-tests.md).) Replay masks the
   incoming request the same way before matching, and answers with the
   masked text; restoring originals would require storing them.
   `PiiCategory` (`gateway-core`) appears in `Redaction`'s API and so
   joins the stable types of ADR-035 decision 4.
10. **The session is the seam, JUnit is a layer on it.** `CassetteSession`
    (builder, store, name, mode, matching, redaction) has no JUnit
    dependency. Besides wrapping a `ProviderAdapter` it records around
    any call given a request and a function that performs it
    (`chat`, `stream`, `embed`), which is what a Spring AI `ChatModel`
    wrapper (#176) needs. `@AetherReplay` and `LiveProviders` live in
    `testkit.junit` and keep one session per test in the extension
    store, like the gateway (ADR-035 decision 8). `LiveProviders` is
    instantiated only when a run can record. The default cassette name
    is the test class and method, with the invocation number for a
    repeated or parameterized test; two test methods of the same name
    are refused until each names its cassette, because sharing one
    silently would replay the wrong exchange.
11. **`SimulatedProvider`.** `madeNoExternalProviderCalls()` used to mean
    "every adapter was a `MockLlm`". A replaying cassette also makes no
    external call, and a recording one does. The gateway's log now asks
    an adapter that implements `SimulatedProvider` whether it is
    simulating, so the assertion passes in replay and fails while
    recording.

## Consequences

- A test can assert on real provider behaviour offline, in
  milliseconds, with the production router between the application and
  the recorded answers.
- The cassette format is a second public contract next to the Java API.
  Version 1 is Experimental with the rest of the TestKit; once released
  as stable, old versions must stay readable.
- Strict reading means a format change is never free: it needs a new
  version and a decoder for the old one. That is the intended price.
- We own a JSON codec. It handles the JSON a cassette needs and is not
  offered as an API.
- Exact matching makes a cassette sensitive to prompt changes. That is
  the point of the tool, and the diff plus `record-missing` keep
  re-recording cheap, but a volatile field (a timestamp in a system
  prompt) must be ignored explicitly or masked with a pattern.
- A replayed answer contains placeholders where the recorded one had
  personal data or secrets. A test that asserts on such a value asserts
  on the placeholder.
- Masking recognises shapes and configured values. It does not know
  that a paragraph is confidential; reviewing the cassette diff remains
  the author's job, and the guide says so.
- The guard looks for credentials only. Personal data that masking
  missed (a name, a postal address) is not detected.
- Token counting and batch calls are passed to the live adapter while
  recording and are not recorded; in replay they report "not
  supported".
- Cassettes were exercised through the OpenAI-compatible and Anthropic
  adapters against stub servers. No cassette has been recorded against
  a real provider API; that needs live keys.
- `@AetherReplay` sends a model name unchanged to every provider, as
  `@AetherTest` does. Per-provider upstream models need the gateway
  builder and a `CassetteSession`.
