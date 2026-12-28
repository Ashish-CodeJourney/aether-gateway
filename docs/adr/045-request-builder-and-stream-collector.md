---
title: "ADR-045: A request builder and a stream collector in gateway-core"
slug: docs/adr/request-builder-and-stream-collector
sidebar:
  order: 45
---

## Status

Accepted (2026-12-28).

## Context

Issue #202. A developer who had only the public guides could not get past the
first example without reading the library's sources. A request is a record with
twelve components and nine constructors, tools are JSON strings, and a stream
is a bare `Flow.Publisher`: reading one with tool calls took the sample
application 130 lines, and the TestKit and the Spring AI module each have a
version of their own.

## Decision

1. **Both live in `gateway-core`, package `core.domain`**, next to the types
   they make and read. They need only the JDK, and an application on the
   starter, one on the TestKit and code inside the gateway all reach them
   without a new dependency. A separate `api` package would mean moving
   published types; the guide lists the types an application uses instead.

2. **The builder adds and replaces nothing.** The record and its constructors
   stay. The builder is immutable, so a common prefix can be kept in a
   constant, and it checks what the record leaves to the provider: the range of
   the temperature, a tool that is not a JSON object, a tool choice without
   tools. Missing parts are reported together by `build()`.

3. **A collected stream is a `ProviderResponse`**, the same `Completion` or
   `ProviderError` the call would have returned without streaming, and not a
   type of its own. Pricing, tool loops and error handling are then written
   once. A failure is an error value, as everywhere in this API, and the text
   that arrived before it is with the listener. A test compares both forms on
   every built-in provider type.

4. **`collect` runs the listener on the calling thread.** That thread waits
   anyway, a listener that writes to a servlet response blocks, and the threads
   that carry a stream must not be blocked. The cost is one hand-over per
   chunk. `collectAsync`, for callers that must not wait, runs it on the
   stream's thread.

5. **One chunk is asked for at a time**, when the listener is done with the one
   before. The reader's own time therefore never counts as the provider's
   silence (ADR-038), and memory does not grow with a slow reader.

6. **Guide examples are test sources.** Every Java block of the starter and
   TestKit guides has to be found, with its imports, in a source file of a
   `guide` test package, which the build compiles and runs.

## Consequences

- A stream does not carry the name the provider gives its model or a time
  stamp, so `response().model()` is the routed model and `created()` the time
  the stream ended.
- A half-received tool call is lost when a stream breaks. That is intended: it
  must not be run.
- `aether-spring-ai` keeps its own assembly, because Spring AI wants a response
  per chunk. The TestKit's `StreamResult` stays as it is, as it shows a test
  the chunks themselves.
