---
title: "ADR-038: Timeouts on every upstream call"
slug: docs/adr/upstream-timeouts
sidebar:
  order: 38
---

## Context

Issue #193. Nothing bounded a call to a provider. The built-in adapters
built their HTTP clients with no connect and no read timeout, and the
router's only limit, a request budget of ten seconds, was checked
between attempts and never during one. A provider that accepted a
connection and then said nothing held the request until the client gave
up. The request never failed over, its bulkhead slot was never given
back, and its circuit breaker never heard about the failure. Fifty such
requests filled the provider's bulkhead and the gateway stopped calling
it for everyone, without ever recording why.

Issue #187 had already settled what a timeout is once something reports
one: `504 provider_timeout`, retryable, counted against the breaker.
What was missing was anything that produced it.

## Decision

1. **Six limits, each with one name.** The name is the key of a
   `timeouts:` block in routing.yaml and, hyphenated, of a property under
   `aether.routing.timeouts`.

   | Limit | Bounds | Default |
   |---|---|---|
   | `connect` | Opening the connection to the provider | 5s |
   | `response` | A call that is not streamed, chat or embeddings: the whole answer, from the start of the attempt | 5m |
   | `firstChunk` | A streamed call: its first chunk, from the start of the attempt | 5m |
   | `streamIdle` | A streamed call: the longest silence between two chunks | 2m |
   | `request` | One request across every attempt, retries, the waits between them and failovers included; for a stream, until its first chunk | 10m |
   | `batchTransfer` | A call a batch makes to its provider, in place of `response` | 30m |

   A limit must be longer than zero and at most one hour. Longer than
   that is read as a mistake in the unit and refused, not applied.

2. **The defaults stop hangs; routes set limits for fast failover.**
   Before this ADR no call was ever cut, so any default is a change for
   a deployment that was working, and a call to a reasoning model that
   is not streamed can rightly run for minutes. The defaults therefore
   only have to stop a call that would otherwise never end: five minutes
   for an answer or a stream's first chunk, two minutes of silence in a
   stream, ten minutes for a request. A route that serves a fast model
   sets limits in seconds, and the routing guide carries that recipe.
   The request budget moves from a fixed ten seconds to ten minutes: at
   ten seconds, now that the budget is enforced during an attempt, every
   call slower than that would have been cut.

3. **Three places set a limit; the most specific wins.** The global
   properties apply to everything. A provider's `timeouts:` block may set
   `connect`, `response`, `firstChunk` and `streamIdle` for that
   provider. A chain route's `timeouts:` block may set `response`,
   `firstChunk`, `streamIdle` and `request` for requests through that
   route. A route wins over its provider and a provider over the global
   value. `request` on a provider and `connect` on a route are errors,
   because a request spans providers and a connection belongs to one. A
   tiered or A/B route has no chain of its own and may not set limits;
   the chain routes it chooses between do. Every mistake in a block (an
   unknown limit, a number without a unit, a value out of range) is an
   error raised when the file is loaded, so a reload with a mistake is
   refused and the previous limits keep serving.

4. **One way to write a duration.** A property and a `timeouts:` block
   accept exactly the same values: a number with a unit (`400ms`, `30s`,
   `2m`, `1h`) or an ISO-8601 duration. A number without a unit is
   refused in both. The properties are therefore bound as text and read
   by the parser routing.yaml uses, not converted by Spring, which
   would read `30` as thirty milliseconds.

5. **Two layers enforce the limits.**

   *The router* bounds every attempt whatever the adapter does. On the
   wall clock, a blocking call runs on a virtual thread of its own and
   the caller waits for it no longer than the limit. When the limit
   passes, the caller gets a timeout at once and the call's thread is
   interrupted. A stream is bounded on its first chunk and on the gap
   between chunks, and cutting it cancels the upstream subscription.
   Every attempt gets the shorter of its own limit and what is left of
   the request's budget, so the budget is now enforced during an attempt
   and not only between two.

   *The built-in adapters* bound their own HTTP calls with the same
   values, handed to them through `ProviderAdapterContext.timeouts()`.
   This layer is what actually closes the socket: the router's interrupt
   or cancellation reaches the HTTP client, which abandons the exchange
   and closes the connection. A custom `ProviderAdapterFactory` reads
   the same values from the same context. One that ignores them is still
   bounded by the router; its request moves on, and its bulkhead slot is
   given back when its call really ends.

   *Fetching a cloud credential is part of the attempt.* The Bedrock,
   Vertex AI and Azure OpenAI adapters may have to fetch credentials or a
   token before they can call the provider. For a stream they do it when
   the stream is subscribed to, on a thread of its own, so a slow
   credential source is cut at `firstChunk` and fails over like a slow
   provider, and the fetch is given up on when the caller goes away.

6. **Silence is counted only while someone is waiting for the
   provider.** The limits on a stream measure the provider, not the
   reader. At both layers the clock for the first chunk and for the gap
   between chunks runs only while the reader has asked for a chunk that
   has not come (`SilenceLimit`, in the core, on plain
   `java.util.concurrent.Flow`). A client that reads slowly or stops
   reading never turns a healthy provider into a `provider_timeout` or
   a failure on its circuit breaker. A timer on every chunk, which is
   what Reactor's `timeout` operator is, cannot tell the two apart.

7. **One HTTP client for the built-in adapters: the JDK's, over
   HTTP/1.1.** Until now the client was whichever one Spring found on
   the classpath: Reactor Netty in the gateway, anything in an
   application using the starter. A limit has to mean the same in both,
   and timeouts cannot be certified across a set of clients nobody
   chose, so the adapters now build their `RestClient` and `WebClient`
   on `java.net.http.HttpClient` explicitly. It is in the JDK, so it
   adds no dependency to the starter, and the upstream failure contract
   (`UpstreamFailureContractTest`) runs every provider type against it.

   What it costs. Calls to providers do not use HTTP/2, which they did
   not before either; with HTTP/1.1 a cancelled call closes its
   connection outright, where an HTTP/2 stream reset would keep it, so
   every call that is cut is followed by a new connection and TLS
   handshake to that provider. The connection pool and its tuning are
   the JDK's. Whether throughput holds against Reactor Netty is measured
   before release and is not settled by this ADR.

   Streamed calls go through a small connector of our own because
   Spring's JDK connector does not cancel: it keeps reading a cancelled
   response body until the provider ends it, which is exactly the
   connection that must be closed. The connector also owns the moment a
   response arrives. A response is an open connection until its body is
   read or cancelled, so one that arrives just as its call is cut or its
   caller goes away is never dropped: exactly one of the response, the
   limit and the cancellation settles the call, and a response that
   loses has its body cancelled, which closes the connection.

   The JDK client asks the JVM's default proxy selector where to send
   each call, so the standard proxy system properties (`https.proxyHost`,
   `http.proxyHost`, `http.nonProxyHosts` and their ports) now apply to
   every upstream call. Reactor Netty ignored them.

8. **What a timeout is.** An attempt cut at a limit is
   `504 provider_timeout`. It counts against the provider's circuit
   breaker and fails over. It is not tried a second time on the same
   provider: every other retryable failure is, but a timeout has already
   cost the request a whole limit, and a provider that was silent for
   that long is unlikely to answer the next call. A silent provider
   therefore costs one limit, not two. The rule is one predicate in the
   core (`FailureClassifier.retriesOnTheSameProvider`), used for chat,
   streams and embeddings, and it holds whether the router cut the call
   or the adapter reported the timeout itself. A stream that stalls
   before its first chunk fails over; one that goes silent after it ends
   with the documented `error` event, because the client already has
   part of an answer. A connection that cannot be opened within
   `connect` is `502 provider_unreachable`, not a timeout: the provider
   never had the request, and that is what the code has always meant.

9. **The wait before a retry is part of the request's time.** It is
   taken from the request's budget. A wait that would outlast what is
   left of the budget is not made: the request moves on to the next
   provider while it still has time for one.

10. **What the client is told when nobody answers.** A chain that runs
    out still answers `502 no_healthy_provider`, with two exceptions that
    answer `504 provider_timeout`: the request's budget ran out, or the
    last provider called did not answer in time. The API contract has
    always documented 504 as "the gateway's own timeout budget exceeded";
    the router answered 502 for it.

11. **A caller that goes away cancels the upstream call.** When the
    client disconnects, the thread serving its request is interrupted.
    Wherever the walk is at that moment (about to call, waiting for a
    provider, waiting before a retry) it ends as `499 request_cancelled`
    for chat, streams and embeddings alike. The upstream call is
    cancelled, the breaker gets its permission back without a success
    or a failure being recorded, no other provider is tried, and the
    thread stays interrupted. A cancelled stream already behaved this
    way. An interrupted thread is refused a bulkhead slot even when one
    is free; a stream takes that refusal as the cancellation it is, not
    as a full bulkhead.

    A credential fetch that is interrupted is cancelled in the same way,
    and what it came back with is not kept. An interrupt closes the
    connection to a metadata server, which looks like a machine that has
    none. Remembering that as "no credentials" would pass the provider
    over for every caller for minutes, so nothing is stored and the next
    caller fetches again.

12. **Batch calls have a limit of their own.** A batch uploads its input
    and downloads its results as whole files, which takes far longer
    than one answer. Its calls are held to `batchTransfer` in place of
    `response`, for every provider type with a batch API. It is a
    property for the whole gateway and is refused in routing.yaml: no
    route serves a batch's file transfers.

13. **A virtual clock is judged, not waited on.** The routers'
    constructors that take a clock (the TestKit's, ADR-035) cannot wait
    on a clock that only moves when a mock moves it. On such a clock a
    call runs on the caller's thread, as before, and is judged when it
    returns: one that took longer than its limit on that clock is a
    timeout and its answer is discarded. Nothing sleeps, and the
    TestKit's hand-over between router and mock, which relies on the
    call staying on one thread, is untouched. The constructors say so
    in their documentation, and the two older ones that take a budget
    and a clock are deprecated in favour of the ones that take the
    limits: before this ADR they only chose the clock the budget was
    read from.

## Consequences

- A request can no longer hang on a provider. With the defaults the
  longest a client waits is the request budget, ten minutes.
- **Behaviour change for calls that were slow but working.** A
  non-streamed call that takes more than five minutes, or a stream whose
  first chunk takes more than five minutes or that pauses for more than
  two, is now cut. Deployments with such models must raise the limit on
  the route or the provider.
- **Behaviour change to the retry rule.** A provider that times out is
  not tried again for the same request. Every other retryable failure
  keeps the one retry it had.
- **With the defaults, failover from a silent provider takes five
  minutes.** That is the price of defaults that never cut a working
  call. Routes that need fast failover must say so; the guide shows how.
- The gateway's upstream HTTP client changes from Reactor Netty to the
  JDK client. Both speak HTTP/1.1 with keep-alive; the connection pool
  and its tuning are now the JDK's (`jdk.httpclient.*` system
  properties). A call that is cut costs a new connection.
- **Proxy system properties now apply to upstream calls.** A JVM that
  sets them for another reason now sends its provider calls through that
  proxy unless the provider's host is in `http.nonProxyHosts`.
- **A property without a unit is refused.** `aether.routing.timeouts.*`
  never existed in a release, so no working configuration breaks.
- Built-in adapters ignore a `RestClient.Builder` or `WebClient.Builder`
  customised by the application: they never used one, but the client is
  now fixed instead of detected.
- A blocking adapter call no longer runs on the caller's thread in the
  gateway and the starter. A custom adapter that reads a thread-local
  set by the caller will not find it unless a carrier brings it there
  (see the addendum). No built-in adapter does.
- On Java 21 to 23 a virtual thread that blocks inside a `synchronized`
  block pins its carrier thread, and a thread waiting to enter one
  cannot be interrupted. The cache that the built-in adapters keep cloud
  credentials and tokens in (Microsoft Entra ID, Google application
  default credentials, the AWS default chain) fetched inside one; it now
  uses a lock a waiting caller can be interrupted in, and nothing else
  in the provider modules blocks inside `synchronized`. A custom adapter
  that does (through an older HTTP or database client) holds a carrier
  for as long as its call hangs. Java 24 and later, and so the gateway
  image, do not pin.
- A custom adapter's `invokeStreaming` must return its publisher
  promptly and do its I/O on subscription. The router bounds the stream,
  not the call that creates it.
- The HTTP layer counts bytes and the router counts chunks. A provider
  that sends only keep-alive comments is alive to the HTTP client and
  silent to the router, which cuts it at `streamIdle`.
- A provider's adapter serves every route, so its HTTP limits are the
  provider's own, raised to the longest value any route through it asks
  for. A shorter route limit is enforced by the router alone.
- On a virtual clock a mock slower than its limit still advances the
  clock by its full latency, where the real gateway would have stopped
  waiting at the limit. The outcome and the budget are right; the
  elapsed time of that one call reads longer than production's.
- Added with #194: errors inside a `200` answer, streams that end before
  they are complete, blocked content and refused keys go through the same
  rule. A refused gateway key joins the timeout as a failure that moves on
  without a second try on the same provider. A `401` counts against the
  circuit breaker. A `403` does not, because one caller's request can cause
  it and a breaker is shared by all callers.
- Added with #188: a wait the provider asks for (`Retry-After` and its
  equivalents) takes the place of the backoff before a second try, and is
  spent from the `request` budget by the same rule: a wait that would
  leave no time is not made. It is made only when no other provider of
  the chain can be called, up to `aether.routing.retry-after.max-wait`;
  until it is over, other requests try the provider last. That pause is kept beside the circuit breaker
  and not in it: one answer is enough to start it, the provider sets its
  length, and it must not read as an outage.

## Addendum, 2026-12-29: follow-ups (#223)

- **A stream starts when it is subscribed to.** `stream()` used to choose
  the provider and take the bulkhead slot and the breaker permission, so
  a stream that was never subscribed to kept its slot for good. All of
  that now happens on subscription. A timer that takes the slot back was
  rejected: it guesses how long a caller may hesitate. Every subscription
  is a request of its own, and a refusal fails the subscription instead
  of being thrown.
- **The caller's context goes with the call.** `CallerContextCarrier` in
  gateway-core is found with `ServiceLoader`; gateway-observability brings
  one for Micrometer's context propagation and one for OpenTelemetry,
  which does nothing where OpenTelemetry is absent. The context is taken
  where a call is made or a stream is subscribed to, and restored for
  every attempt and for a credential fetch. A carrier that fails is passed
  over. Carriers have an order, and OpenTelemetry's comes after
  Micrometer's: bringing an observation back makes its span current,
  which would hide a span the caller had made current inside it. A port, because the core and the router may not depend on a
  tracing library. Calls are also started through an executor rather than
  `Thread.start()`, because tracing agents follow only the former.
- **HTTP clients are closed when no adapter uses them.** The shared
  clients are held weakly and the adapters hold them strongly. After a
  reload the garbage collector ends a client nobody uses once its last
  call is over. Closing at the reload was rejected: a stream of a replaced
  adapter may still be running, and counting users would need every
  adapter to have an end of life.
- **A failed credential fetch is shared.** Callers that were waiting for
  the fetch get its failure instead of each trying again in turn, which
  made the last of them wait for the sum. The failure is not cached: a
  caller that comes later tries again. A fetch that was given up on is
  nobody's failure. Service-account tokens use the same cache.
- **What precedes a call is inside its limit for streams too.** The
  repeated address check and the build of a provider that could not be
  built at load run on subscription and away from the subscriber's
  thread, so `firstChunk` cuts them. Asking which parameters a provider
  ignores never builds it, as nothing bounds that question.
- **The build belongs to no request.** It runs on a thread of its own,
  and every request, the one that starts it included, waits for it within
  its own limit and shares the result, a failure or an `Error` too. So a
  burst after a restart costs one build, and a request that is cut off
  does not end it. Each one that waits holds a bulkhead slot, so the part
  of a burst that is larger than the bulkhead (50 calls by default) is
  still turned away with `bulkhead_full`. Streams wait on virtual
  threads: on Reactor's shared pool a burst could hold every thread that
  the build itself needs. Token counts, batches and the provider status
  have no limit and do not wait for a build of another request.
- **The pause before the next build counts from the end of a failed
  one.** Counted from its start, a build that needs longer than the pause
  to fail would leave none, and nearly every request would wait for it.
- **A build that does not end does not shut the provider out.** After 5
  seconds the next request starts one more beside it, and the first that
  succeeds serves everybody. Nobody can tell a slow build from one that
  hangs, so the older one goes on. Of the two, the newer one is given up
  on for the next one, each with twice the time of the one before.
- **Finding out what a provider ignores is no failure of it.** The first
  call builds such a provider, so the router asks again once it is
  answered and reports what was dropped, as for any later request. A
  strict request is checked between the build and the call. A provider it
  may not be sent to is taken out of its chain: nothing was sent, no
  attempt is counted and the breaker gets its permission back. The next
  provider is tried, or the request is refused with
  `400 unsupported_parameter` when none is left. Whether the provider is
  built is read before what it ignores, so a build by another request in
  between cannot make a guess pass for an answer. Observers are told of
  the try when it starts, before the build, so the building try names no
  ignored parameters to them. A build that fails stays
  `provider_unreachable`.
- **The request that builds a provider is told what the next one is.**
  When a strict request has only such providers left, nobody knows yet
  whether the provider that has just failed was the last. The end of that
  attempt is kept back until the next call finds out, at the latest until
  its first chunk, its answer or the end of the request, however that
  comes about: then it is reported once, as `failed_over` or
  `failed`, and a provider without credentials ends the request with
  `401 provider_credentials_missing` as it does at the end of any chain.
  The end is reported with the time that has passed since
  (`endedEarlier`), so spans and durations are right; an observer that
  only implements `ended` hears of it late.
  Building the provider ahead of its turn was rejected: it would need a
  call of its own with a limit, a slot and a breaker permission.
- **The connect-timeout tests cannot be skipped unseen.** They look for an
  unanswered address in several ways and fail in CI when there is none.
