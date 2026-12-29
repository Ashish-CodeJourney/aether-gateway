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
   the temperature, a tool or its parameters that are not a JSON object, two
   tools of one name, a tool result no earlier message asked for, a tool choice
   without tools. What is wrong with the whole request is reported together by
   `build()`. The JSON check is a small reader in `core.domain`, because the
   module has no JSON library. When the messages change, what was derived from
   the old ones is cleared, in the builder and in `withMessages`: the
   registered prompt that keys the cache, and the flags on tool results.

3. **A collected stream is a `ProviderResponse`**, the same `Completion` or
   `ProviderError` the call would have returned without streaming, and not a
   type of its own. Pricing, tool loops and error handling are then written
   once. A failure is an error value, as everywhere in this API, and the text
   that arrived before it is with the listener. A test compares both forms,
   answers and errors, on every built-in provider type.

4. **A whole answer stays an answer, and half an answer is an error.** An answer
   is complete with the chunk that is marked `last`. The collector returns it
   at once and cancels the stream, so what the provider's connection does
   afterwards cannot delay the answer, replace it with an error or add to it.
   Usage may follow the finish reason, so the finish reason alone does not end
   the reading: every built-in adapter marks the chunk that has both, and holds
   the finish reason back until it has the usage or the stream ends. A
   publisher that gives a finish reason and marks nothing last is read to its
   end, and a failure or a timeout after the finish reason does not take the
   answer away. The adapters read up to 256 chunks ahead of the reader and
   pass a failure on after those, so a lost connection does not overtake them.
   Of a reader that is further behind it still takes the rest: the bound is the
   price of not letting memory grow with a slow reader. Content is never held
   back with a Gemini finish reason, only the end of the answer is. An
   OpenAI-compatible server that gives a finish reason, never sends `[DONE]` and
   stays connected ends in a timeout. A stream that merely stops is
   `provider_connection_lost`, as the adapters report it, whatever adapter it
   came from. A tool call whose arguments are not complete JSON is
   `provider_invalid_response`. A guessed finish reason would let an
   application run a tool on half its arguments.

5. **`collect` runs the listener on the calling thread.** That thread waits
   anyway, a listener that writes to a servlet response blocks, and the threads
   that carry a stream must not be blocked. The cost is one hand-over per
   chunk. `collectAsync`, for callers that must not wait, runs it on the
   stream's thread.

6. **One chunk is asked for at a time**, when the listener is done with the one
   before. The reader's own time therefore never counts as the provider's
   silence (ADR-038), and memory does not grow with a slow reader.

7. **Guide examples are test sources.** Every Java block of the starter and
   TestKit guides has to be found, with its imports, in a source file of a
   `guide` test package, which the build compiles and runs.

## Consequences

- A collected stream is cancelled rather than read to the end of the response.
  The router counts that as served. The TestKit's log and cassettes show a
  stream cancelled after its last chunk as completed. An HTTP/1.1 connection
  whose response had not ended by then is closed and not reused.
- A stream does not carry the name the provider gives its model or a time
  stamp, so `response().model()` is the routed model and `created()` the time
  the stream ended.
- A half-received tool call is lost when a stream breaks. That is intended: it
  must not be run.
- Tool calls are told apart by index and, where a server sends the same index
  or none for all of them, by id (`ToolCallNumbering`). Another id begins another
  call only with another function name, or once the arguments of the call before
  are whole, because some servers change the id with every fragment. The adapters for the
  OpenAI format use it too, so every reader of a stream gets numbered calls.
- `aether-spring-ai` keeps its own assembly, because Spring AI wants a response
  per chunk. The TestKit's `StreamResult` stays as it is, as it shows a test
  the chunks themselves.
