package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The routers bound every attempt in time, whatever the
 * adapter does. A provider that never answers is cut at its limit or at
 * what is left of the request's time, the upstream call is cancelled, the
 * failure counts against the provider's circuit breaker, its bulkhead
 * slot comes back, and the request moves on to the next provider.
 *
 * <p>The tests on the real clock use limits of a few hundred
 * milliseconds; the ones on an injected clock use the default limits and
 * must not sleep at all.
 */
class UpstreamTimeoutRoutingTest {

    private static final int BULKHEAD_SLOTS = 25;
    private static final Duration SHORT = Duration.ofMillis(250);
    private static final Duration WELL_WITHIN_A_TEST = Duration.ofSeconds(10);

    private static final String PRIMARY = "primary";
    private static final String FALLBACK = "fallback";

    private static UpstreamTimeouts limits(Map<UpstreamLimit, Duration> shortened) {
        return UpstreamTimeouts.DEFAULTS.with(TimeoutOverrides.of(shortened));
    }

    private static ChatCompletionRequest chat(boolean stream) {
        return new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), stream);
    }

    private static ProviderResponse.Completion completion(String text) {
        return new ProviderResponse.Completion(new ChatCompletionResponse("id", "chat.completion", 0L, "m",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", text), "stop")), Usage.of(1, 1)));
    }

    private static ProviderResponse.StreamChunk chunk(String content) {
        return new ProviderResponse.StreamChunk("s", 0, content, false);
    }

    /** A provider that accepts a call and never answers it. */
    private static final class Hanging implements ProviderAdapter {
        private final String name;
        private final boolean honoursCancellation;
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicInteger cancelled = new AtomicInteger();
        private final AtomicInteger inFlight = new AtomicInteger();
        private final List<String> threads = new CopyOnWriteArrayList<>();

        private Hanging(String name, boolean honoursCancellation) {
            this.name = name;
            this.honoursCancellation = honoursCancellation;
        }

        static Hanging named(String name) {
            return new Hanging(name, true);
        }

        static Hanging ignoringCancellation(String name) {
            return new Hanging(name, false);
        }

        private <T> T hang() {
            calls.incrementAndGet();
            inFlight.incrementAndGet();
            threads.add(Thread.currentThread().getName());
            try {
                if (honoursCancellation) {
                    release.await();
                } else {
                    while (release.getCount() > 0) {
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
                        Thread.interrupted();
                    }
                }
            } catch (InterruptedException e) {
                cancelled.incrementAndGet();
                Thread.currentThread().interrupt();
            } finally {
                inFlight.decrementAndGet();
            }
            throw new IllegalStateException("the call was cancelled before any answer");
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return hang();
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            return hang();
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.<ProviderResponse.StreamChunk>never()
                    .doOnSubscribe(subscription -> inFlight.incrementAndGet())
                    .doOnCancel(() -> {
                        cancelled.incrementAndGet();
                        inFlight.decrementAndGet();
                    }));
        }
    }

    /** A stream that sends its first chunk and then goes silent without ending. */
    private static final class StallingAfterFirstChunk implements ProviderAdapter {
        private final AtomicInteger cancelled = new AtomicInteger();

        @Override
        public String providerName() {
            return PRIMARY;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException("streaming-only fake");
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.concat(Flux.just(chunk("Hel")), Flux.<ProviderResponse.StreamChunk>never())
                    .doOnCancel(cancelled::incrementAndGet));
        }
    }

    /**
     * A stream that answers its cancellation with a failure of its own,
     * before the cancel has even returned: the worst moment at which an
     * HTTP client's report of a call it was told to give up can arrive.
     */
    private static final class FailingWhenCancelled implements ProviderAdapter {
        private final List<ProviderResponse.StreamChunk> chunks;
        private final AtomicInteger cancelled = new AtomicInteger();

        private final Runnable beforeItsChunks;

        private FailingWhenCancelled(ProviderResponse.StreamChunk... chunks) {
            this(() -> { }, chunks);
        }

        private FailingWhenCancelled(Runnable beforeItsChunks, ProviderResponse.StreamChunk... chunks) {
            this.beforeItsChunks = beforeItsChunks;
            this.chunks = List.of(chunks);
        }

        @Override
        public String providerName() {
            return PRIMARY;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException("streaming-only fake");
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
                private final AtomicBoolean asked = new AtomicBoolean();

                @Override
                public void request(long items) {
                    if (asked.compareAndSet(false, true)) {
                        beforeItsChunks.run();
                        chunks.forEach(subscriber::onNext);
                    }
                }

                @Override
                public void cancel() {
                    if (cancelled.incrementAndGet() == 1) {
                        subscriber.onError(new ProviderStreamException(502, "provider_invalid_response", "the call was cancelled", true));
                    }
                }
            });
        }
    }

    private static class Healthy implements ProviderAdapter {
        private final String name;
        private final AtomicInteger calls = new AtomicInteger();

        private Healthy(String name) {
            this.name = name;
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return completion("from " + name);
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.just(chunk("from "), chunk(name)));
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            calls.incrementAndGet();
            return new EmbeddingOutcome.Success(new EmbeddingResponse("m", List.of(new Embedding(0, List.of(0.1f))), 1));
        }
    }

    /** A provider whose every call takes a fixed time on an injected clock, and no real time at all. */
    private static final class TakingOnTheClock implements ProviderAdapter {
        private final String name;
        private final AtomicLong clockNanos;
        private final Duration takes;
        private final AtomicInteger calls = new AtomicInteger();

        private TakingOnTheClock(String name, AtomicLong clockNanos, Duration takes) {
            this.name = name;
            this.clockNanos = clockNanos;
            this.takes = takes;
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            calls.incrementAndGet();
            clockNanos.addAndGet(takes.toNanos());
            return completion("from " + name);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            calls.incrementAndGet();
            clockNanos.addAndGet(takes.toNanos());
            return new EmbeddingOutcome.Success(new EmbeddingResponse("m", List.of(new Embedding(0, List.of(0.1f))), 1));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.just("one", "two", "three").map(content -> {
                clockNanos.addAndGet(takes.toNanos());
                return chunk(content);
            }));
        }
    }

    /** A provider that answers every call at once with a failure another provider may not have. */
    private static final class Unavailable implements ProviderAdapter {
        private final String name;
        private final AtomicInteger calls = new AtomicInteger();

        private Unavailable(String name) {
            this.name = name;
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return new ProviderResponse.ProviderError("provider_error", "unavailable", 503, false);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            calls.incrementAndGet();
            return new EmbeddingOutcome.Failure(new ProviderResponse.ProviderError("provider_error", "unavailable", 503, false));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(new ProviderStreamException(503, "provider_error", "unavailable", false)));
        }
    }

    /** A provider whose stream is as long as the reader cares to read. */
    private static final class Streaming implements ProviderAdapter {
        private static final int CHUNKS = 1000;
        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public String providerName() {
            return PRIMARY;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException("streaming-only fake");
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.range(0, CHUNKS).map(index -> chunk("chunk " + index)));
        }
    }

    /** A reader that takes chunks only when the test tells it to. */
    private static final class SlowReader implements Flow.Subscriber<ProviderResponse.StreamChunk> {
        private final AtomicInteger chunks = new AtomicInteger();
        private final java.util.concurrent.atomic.AtomicReference<Throwable> error = new java.util.concurrent.atomic.AtomicReference<>();
        private final AtomicBoolean completed = new AtomicBoolean();
        private volatile Flow.Subscription subscription;

        @Override
        public void onSubscribe(Flow.Subscription upstream) {
            subscription = upstream;
        }

        @Override
        public void onNext(ProviderResponse.StreamChunk chunk) {
            chunks.incrementAndGet();
        }

        @Override
        public void onError(Throwable failure) {
            error.set(failure);
        }

        @Override
        public void onComplete() {
            completed.set(true);
        }
    }

    /** A wait before a retry that is always the same, where the real one is random. */
    private static RetryBackoff waiting(Duration beforeEachRetry) {
        return new RetryBackoff(0, 0) {
            @Override
            public long delayMillis(int attempt, java.util.Random random) {
                return beforeEachRetry.toMillis();
            }
        };
    }

    private static void assertCancelledAndNothingHeldAgainst(String provider, Resilience resilience, ProviderResponse.ProviderError error) {
        assertThat(error.errorCode()).isEqualTo("request_cancelled");
        assertThat(error.httpStatus()).isEqualTo(499);
        assertThat(error.retryable()).isFalse();
        assertThat(resilience.breakerOf(provider).getNumberOfFailedCalls()).isZero();
        assertThat(resilience.freeSlotsOf(provider)).isEqualTo(BULKHEAD_SLOTS);
    }

    /** One route over the given providers, in order, with optional limits of the route's and of each provider's own. */
    private static final class Routing implements RoutingSource {
        private final Map<String, ProviderAdapter> adapters = new LinkedHashMap<>();
        private final Map<String, TimeoutOverrides> providerTimeouts = new LinkedHashMap<>();
        private TimeoutOverrides routeTimeouts = TimeoutOverrides.NONE;

        static Routing of(ProviderAdapter... inOrder) {
            Routing routing = new Routing();
            List.of(inOrder).forEach(adapter -> routing.adapters.put(adapter.providerName(), adapter));
            return routing;
        }

        Routing routeLimits(Map<UpstreamLimit, Duration> limits) {
            this.routeTimeouts = TimeoutOverrides.of(limits);
            return this;
        }

        Routing providerLimits(String provider, Map<UpstreamLimit, Duration> limits) {
            providerTimeouts.put(provider, TimeoutOverrides.of(limits));
            return this;
        }

        private RouteConfig route() {
            return new RouteConfig("alias", adapters.keySet().stream().map(name -> new ChainMember(name, "m", null)).toList())
                    .withTimeouts(routeTimeouts);
        }

        @Override
        public Optional<RouteConfig> routeFor(String alias) {
            return Optional.of(route());
        }

        @Override
        public Optional<ProviderAdapter> adapterFor(String providerName) {
            return Optional.ofNullable(adapters.get(providerName));
        }

        @Override
        public Map<String, RouteConfig> allRoutes() {
            return Map.of("alias", route());
        }

        @Override
        public TimeoutOverrides timeoutsFor(String providerName) {
            return providerTimeouts.getOrDefault(providerName, TimeoutOverrides.NONE);
        }
    }

    /** Interrupts the calling thread when a provider's adapter is looked up: after the walk began, before a slot is taken. */
    private record InterruptingTheCallerOnceItsWalkHasBegun(Routing routing) implements RoutingSource {
        @Override
        public Optional<RouteConfig> routeFor(String alias) {
            return routing.routeFor(alias);
        }

        @Override
        public Optional<ProviderAdapter> adapterFor(String providerName) {
            Thread.currentThread().interrupt();
            return routing.adapterFor(providerName);
        }

        @Override
        public Map<String, RouteConfig> allRoutes() {
            return routing.allRoutes();
        }
    }

    /** The registries the chat and embeddings routers share, as they do in the gateway. */
    private static final class Resilience {
        private final CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        private final BulkheadRegistry bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(BULKHEAD_SLOTS).build());

        ResilientRouter chat(RoutingSource routing, UpstreamTimeouts limits, int retries) {
            return chat(routing, limits, retries, new RetryBackoff(0, 0));
        }

        ResilientRouter chat(RoutingSource routing, UpstreamTimeouts limits, int retries, RetryBackoff backoff) {
            return new ResilientRouter(routing, breakers, bulkheads, backoff, retries, limits, null);
        }

        ResilientEmbeddingRouter embeddings(RoutingSource routing, UpstreamTimeouts limits, int retries, RetryBackoff backoff) {
            return new ResilientEmbeddingRouter(routing, breakers, bulkheads, backoff, retries, limits, null);
        }

        ResilientRouter chatOn(AtomicLong clockNanos, RoutingSource routing, UpstreamTimeouts limits, int retries) {
            return new ResilientRouter(routing, breakers, bulkheads, new RetryBackoff(0, 0), retries, limits, null, clockNanos::get);
        }

        ResilientEmbeddingRouter embeddings(RoutingSource routing, UpstreamTimeouts limits, int retries) {
            return new ResilientEmbeddingRouter(routing, breakers, bulkheads, new RetryBackoff(0, 0), retries, limits, null);
        }

        ResilientEmbeddingRouter embeddingsOn(AtomicLong clockNanos, RoutingSource routing, UpstreamTimeouts limits, int retries) {
            return new ResilientEmbeddingRouter(routing, breakers, bulkheads, new RetryBackoff(0, 0), retries, limits, null, clockNanos::get);
        }

        CircuitBreaker.Metrics breakerOf(String provider) {
            return breakers.circuitBreaker(provider + ":m").getMetrics();
        }

        int freeSlotsOf(String provider) {
            return bulkheads.bulkhead(provider).getMetrics().getAvailableConcurrentCalls();
        }
    }

    private record Streamed(List<String> contents, Throwable error) {
    }

    private static Streamed drain(Flow.Publisher<ProviderResponse.StreamChunk> publisher) {
        List<String> contents = new CopyOnWriteArrayList<>();
        Throwable[] error = new Throwable[1];
        JdkFlowAdapter.flowPublisherToFlux(publisher)
                .doOnNext(chunk -> contents.add(chunk.deltaContent()))
                .onErrorResume(failure -> {
                    error[0] = failure;
                    return Flux.empty();
                })
                .blockLast(WELL_WITHIN_A_TEST);
        return new Streamed(List.copyOf(contents), error[0]);
    }

    private static void await(String what, java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + WELL_WITHIN_A_TEST.toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(condition.getAsBoolean()).as(what).isTrue();
    }

    private static Duration timed(Runnable call) {
        long started = System.nanoTime();
        call.run();
        return Duration.ofNanos(System.nanoTime() - started);
    }

    // ---- a call that is not streamed ----

    @Test
    void aProviderThatNeverAnswersIsCutAtItsResponseLimitAndTheRequestFailsOver() throws InterruptedException {
        Hanging primary = Hanging.named(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        RecordingAttemptObserver attempts = new RecordingAttemptObserver();
        ResilientRouter router = resilience.chat(Routing.of(primary, fallback), limits(Map.of(UpstreamLimit.RESPONSE, SHORT)), 0);
        ProviderResponse[] response = new ProviderResponse[1];

        Duration took = timed(() -> response[0] = router.complete(chat(false), attempts));

        assertThat(response[0]).isInstanceOfSatisfying(ProviderResponse.Completion.class, served -> {
            assertThat(served.servedByProvider()).isEqualTo(FALLBACK);
            assertThat(served.failoverChain()).containsExactly(PRIMARY, FALLBACK);
        });
        assertThat(took).isBetween(SHORT, Duration.ofSeconds(5));
        assertThat(attempts.events()).containsExactly(
                "start primary#1", "end primary#1 failed_over provider_timeout", "start fallback#2", "end fallback#2 served");
        await("the upstream call is cancelled", () -> primary.cancelled.get() == 1);
        await("the hung call's thread has ended", () -> primary.inFlight.get() == 0);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
        assertThat(resilience.breakerOf(FALLBACK).getNumberOfSuccessfulCalls()).isEqualTo(1);
        await("the provider's bulkhead slot is back", () -> resilience.freeSlotsOf(PRIMARY) == BULKHEAD_SLOTS);
    }

    @Test
    void aTimedOutProviderIsNotAskedAgainAndTheRequestFailsOverAtOnce() {
        Hanging primary = Hanging.named(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        RecordingAttemptObserver attempts = new RecordingAttemptObserver();
        ResilientRouter router = resilience.chat(Routing.of(primary, fallback), limits(Map.of(UpstreamLimit.RESPONSE, SHORT)), 1);

        ProviderResponse response = router.complete(chat(false), attempts);

        assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                served -> assertThat(served.servedByProvider()).isEqualTo(FALLBACK));
        assertThat(primary.calls).hasValue(1);
        assertThat(attempts.events()).containsExactly(
                "start primary#1", "end primary#1 failed_over provider_timeout",
                "start fallback#2", "end fallback#2 served");
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    void anAttemptIsCutAtWhatIsLeftOfTheRequestsTimeEvenWhenItsOwnLimitIsLonger() throws InterruptedException {
        Hanging primary = Hanging.named(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(primary, fallback), limits(Map.of(UpstreamLimit.REQUEST, SHORT)), 1);
        ProviderResponse[] response = new ProviderResponse[1];

        Duration took = timed(() -> response[0] = router.complete(chat(false)));

        assertThat(took).isBetween(SHORT, Duration.ofSeconds(5));
        assertThat(response[0]).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.errorCode()).isEqualTo("provider_timeout");
            assertThat(error.httpStatus()).isEqualTo(504);
            assertThat(error.message()).contains("timeouts.request").contains(PRIMARY);
            assertThat(error.failoverChain()).containsExactly(PRIMARY);
        });
        assertThat(primary.calls).hasValue(1);
        assertThat(fallback.calls).hasValue(0);
        await("the upstream call is cancelled", () -> primary.cancelled.get() == 1);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    void whenTheLastProviderTriedTimesOutTheClientGetsA504ProviderTimeout() {
        Hanging only = Hanging.named(PRIMARY);
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(only), limits(Map.of(UpstreamLimit.RESPONSE, SHORT)), 0);

        ProviderResponse response = router.complete(chat(false));

        assertThat(response).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.errorCode()).isEqualTo("provider_timeout");
            assertThat(error.httpStatus()).isEqualTo(504);
            assertThat(error.message()).contains(PRIMARY).contains("timeouts.response");
            assertThat(error.attemptCount()).isEqualTo(1);
        });
    }

    @Test
    void aProviderThatIgnoresCancellationCannotHoldTheRequestAndKeepsItsBulkheadSlotOnlyWhileItReallyRuns() throws InterruptedException {
        Hanging stubborn = Hanging.ignoringCancellation(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(stubborn, fallback), limits(Map.of(UpstreamLimit.RESPONSE, SHORT)), 0);
        ProviderResponse[] response = new ProviderResponse[1];

        Duration took = timed(() -> response[0] = router.complete(chat(false)));

        assertThat(took).isLessThan(Duration.ofSeconds(5));
        assertThat(response[0]).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                served -> assertThat(served.servedByProvider()).isEqualTo(FALLBACK));
        assertThat(stubborn.inFlight).hasValue(1);
        assertThat(resilience.freeSlotsOf(PRIMARY)).isEqualTo(BULKHEAD_SLOTS - 1);

        stubborn.release.countDown();

        await("the slot comes back once the call has really ended", () -> resilience.freeSlotsOf(PRIMARY) == BULKHEAD_SLOTS);
    }

    @Test
    void aCallerThatStopsWaitingCancelsTheUpstreamCallAndNothingIsHeldAgainstTheProvider() throws Exception {
        Hanging primary = Hanging.named(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        RecordingAttemptObserver attempts = new RecordingAttemptObserver();
        ResilientRouter router = resilience.chat(Routing.of(primary, fallback), UpstreamTimeouts.DEFAULTS, 1);
        try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<ProviderResponse> call = callers.submit(() -> router.complete(chat(false), attempts));
            await("the provider is being called", () -> primary.inFlight.get() == 1);

            call.cancel(true);

            await("the upstream call is cancelled", () -> primary.cancelled.get() == 1);
            await("the attempt is closed", () -> attempts.events().size() == 2);
        }
        assertThat(attempts.events()).containsExactly("start primary#1", "end primary#1 failed cancelled");
        assertThat(fallback.calls).hasValue(0);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isZero();
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfSuccessfulCalls()).isZero();
        await("the provider's bulkhead slot is back", () -> resilience.freeSlotsOf(PRIMARY) == BULKHEAD_SLOTS);
    }

    @Test
    void manyRequestsToAHungProviderLeaveNoThreadBlockedAndNoBulkheadSlotTakenOnceTheyHaveTimedOut() throws Exception {
        int hungRequests = BULKHEAD_SLOTS;
        Hanging primary = Hanging.named(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(primary, fallback), limits(Map.of(UpstreamLimit.RESPONSE, SHORT)), 0);

        try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ProviderResponse>> calls = IntStream.range(0, hungRequests)
                    .mapToObj(call -> callers.submit(() -> router.complete(chat(false))))
                    .toList();
            for (Future<ProviderResponse> call : calls) {
                assertThat(call.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                        served -> assertThat(served.servedByProvider()).isEqualTo(FALLBACK));
            }
        }

        assertThat(primary.calls).hasValue(hungRequests);
        await("every hung call was cancelled", () -> primary.cancelled.get() == hungRequests);
        await("no thread is left inside the provider", () -> primary.inFlight.get() == 0);
        await("every bulkhead slot is back", () -> resilience.freeSlotsOf(PRIMARY) == BULKHEAD_SLOTS);
    }

    @Test
    void anAdapterIsCalledOnAThreadOfTheRoutersOwnSoItCanBeCancelledWithoutTouchingTheCallersThread() {
        Hanging primary = Hanging.named(PRIMARY);
        ResilientRouter router = new Resilience().chat(Routing.of(primary, new Healthy(FALLBACK)),
                limits(Map.of(UpstreamLimit.RESPONSE, SHORT)), 0);

        router.complete(chat(false));

        assertThat(primary.threads).allSatisfy(name -> assertThat(name).startsWith("aether-upstream-call"));
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    // ---- the limits a provider and a route set ----

    @Test
    void aRoutesLimitWinsOverItsProvidersAndAProvidersOverTheDefault() {
        AtomicLong clockNanos = new AtomicLong();
        Duration providerLimit = Duration.ofSeconds(10);
        Duration routeLimit = Duration.ofSeconds(3);

        assertThat(servedBy(clockNanos, Duration.ofSeconds(60), Routing::of)).isEqualTo(PRIMARY);
        assertThat(servedBy(clockNanos, Duration.ofSeconds(15),
                adapters -> Routing.of(adapters).providerLimits(PRIMARY, Map.of(UpstreamLimit.RESPONSE, providerLimit)))).isEqualTo(FALLBACK);
        assertThat(servedBy(clockNanos, Duration.ofSeconds(5),
                adapters -> Routing.of(adapters).providerLimits(PRIMARY, Map.of(UpstreamLimit.RESPONSE, providerLimit)))).isEqualTo(PRIMARY);
        assertThat(servedBy(clockNanos, Duration.ofSeconds(5),
                adapters -> Routing.of(adapters).providerLimits(PRIMARY, Map.of(UpstreamLimit.RESPONSE, providerLimit))
                        .routeLimits(Map.of(UpstreamLimit.RESPONSE, routeLimit)))).isEqualTo(FALLBACK);
        assertThat(servedBy(clockNanos, Duration.ofSeconds(60),
                adapters -> Routing.of(adapters).providerLimits(PRIMARY, Map.of(UpstreamLimit.RESPONSE, providerLimit))
                        .routeLimits(Map.of(UpstreamLimit.RESPONSE, Duration.ofMinutes(4))))).isEqualTo(PRIMARY);
    }

    private static String servedBy(AtomicLong clockNanos, Duration primaryTakes, java.util.function.Function<ProviderAdapter[], Routing> routing) {
        ProviderAdapter[] adapters = {new TakingOnTheClock(PRIMARY, clockNanos, primaryTakes), new Healthy(FALLBACK)};
        ProviderResponse response = new Resilience().chatOn(clockNanos, routing.apply(adapters), UpstreamTimeouts.DEFAULTS, 0)
                .complete(chat(false));
        return ((ProviderResponse.Completion) response).servedByProvider();
    }

    @Test
    void aRoutesWholeRequestLimitReplacesTheDefaultOne() {
        AtomicLong clockNanos = new AtomicLong();
        TakingOnTheClock primary = new TakingOnTheClock(PRIMARY, clockNanos, Duration.ofSeconds(40));
        Healthy fallback = new Healthy(FALLBACK);
        Routing routing = Routing.of(primary, fallback).routeLimits(Map.of(UpstreamLimit.REQUEST, Duration.ofSeconds(30)));

        ProviderResponse response = new Resilience().chatOn(clockNanos, routing, UpstreamTimeouts.DEFAULTS, 0).complete(chat(false));

        assertThat(response).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.errorCode()).isEqualTo("provider_timeout");
            assertThat(error.message()).contains("30s");
        });
        assertThat(fallback.calls).hasValue(0);
    }

    // ---- an injected clock: the path the TestKit takes ----

    @Test
    void onAnInjectedClockAProviderSlowerThanItsLimitTimesOutAndFailsOverWithoutAnythingSleeping() {
        AtomicLong clockNanos = new AtomicLong();
        TakingOnTheClock primary = new TakingOnTheClock(PRIMARY, clockNanos, Duration.ofMinutes(10));
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        RecordingAttemptObserver attempts = new RecordingAttemptObserver();
        ResilientRouter router = resilience.chatOn(clockNanos, Routing.of(primary, fallback), UpstreamTimeouts.DEFAULTS, 1);
        ProviderResponse[] response = new ProviderResponse[1];
        String callerThread = Thread.currentThread().getName();

        Duration took = timed(() -> response[0] = router.complete(chat(false), attempts));

        assertThat(took).isLessThan(Duration.ofSeconds(2));
        assertThat(response[0]).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                served -> assertThat(served.servedByProvider()).isEqualTo(FALLBACK));
        assertThat(attempts.events()).containsExactly(
                "start primary#1", "end primary#1 failed_over provider_timeout",
                "start fallback#2", "end fallback#2 served");
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
        assertThat(resilience.freeSlotsOf(PRIMARY)).isEqualTo(BULKHEAD_SLOTS);
        assertThat(Thread.currentThread().getName()).isEqualTo(callerThread);
    }

    @Test
    void onAnInjectedClockATimedOutAttemptCostsTheRequestItsLimitAndNotHoweverLongTheProviderWouldHaveTaken() {
        AtomicLong clockNanos = new AtomicLong();
        TakingOnTheClock primary = new TakingOnTheClock(PRIMARY, clockNanos, Duration.ofHours(3));
        TakingOnTheClock fallback = new TakingOnTheClock(FALLBACK, clockNanos, Duration.ofSeconds(50));

        ProviderResponse response = new Resilience().chatOn(clockNanos, Routing.of(primary, fallback), UpstreamTimeouts.DEFAULTS, 1)
                .complete(chat(false));

        assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                served -> assertThat(served.servedByProvider()).isEqualTo(FALLBACK));
        assertThat(primary.calls).hasValue(1);
    }

    @Test
    void onAnInjectedClockAnAttemptRunsOnTheCallersThread() {
        AtomicLong clockNanos = new AtomicLong();
        List<String> threads = new CopyOnWriteArrayList<>();
        ProviderAdapter recording = new Healthy(PRIMARY) {
            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                threads.add(Thread.currentThread().getName());
                return super.invoke(request);
            }
        };

        new Resilience().chatOn(clockNanos, Routing.of(recording), UpstreamTimeouts.DEFAULTS, 0).complete(chat(false));

        assertThat(threads).containsExactly(Thread.currentThread().getName());
    }

    @Test
    void onAnInjectedClockAStreamSlowerThanItsFirstChunkLimitFailsOverAndOneThatStallsLaterEndsWithATimeout() {
        AtomicLong clockNanos = new AtomicLong();
        Healthy fallback = new Healthy(FALLBACK);

        Streamed slowToStart = drain(new Resilience()
                .chatOn(clockNanos, Routing.of(new TakingOnTheClock(PRIMARY, clockNanos, Duration.ofMinutes(6)), fallback), UpstreamTimeouts.DEFAULTS, 0)
                .stream(chat(true)));
        Streamed stallsBetweenChunks = drain(new Resilience()
                .chatOn(clockNanos, Routing.of(new TakingOnTheClock(PRIMARY, clockNanos, Duration.ofSeconds(150)), fallback), UpstreamTimeouts.DEFAULTS, 0)
                .stream(chat(true)));

        assertThat(slowToStart.contents()).containsExactly("from ", FALLBACK);
        assertThat(slowToStart.error()).isNull();
        assertThat(stallsBetweenChunks.contents()).containsExactly("one");
        assertThat(stallsBetweenChunks.error()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.errorCode()).isEqualTo("provider_timeout");
            assertThat(failure.httpStatus()).isEqualTo(504);
            assertThat(failure.getMessage()).contains("timeouts.streamIdle");
        });
    }

    // ---- a stream ----

    @Test
    void aStreamThatNeverSendsAChunkIsCutAtItsFirstChunkLimitAndFailsOver() throws InterruptedException {
        Hanging primary = Hanging.named(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        RecordingAttemptObserver attempts = new RecordingAttemptObserver();
        ResilientRouter router = resilience.chat(Routing.of(primary, fallback), limits(Map.of(UpstreamLimit.FIRST_CHUNK, SHORT)), 0);
        Streamed[] streamed = new Streamed[1];

        Duration took = timed(() -> streamed[0] = drain(router.stream(chat(true), attempts)));

        assertThat(streamed[0].contents()).containsExactly("from ", FALLBACK);
        assertThat(streamed[0].error()).isNull();
        assertThat(took).isBetween(SHORT, Duration.ofSeconds(5));
        assertThat(attempts.events()).containsExactly(
                "start primary#1", "end primary#1 failed_over provider_timeout", "start fallback#2", "end fallback#2 served");
        assertThat(primary.cancelled).hasValue(1);
        assertThat(primary.inFlight).hasValue(0);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
        await("the provider's bulkhead slot is back", () -> resilience.freeSlotsOf(PRIMARY) == BULKHEAD_SLOTS);
    }

    @Test
    void aStreamsFirstChunkIsAlsoBoundedByWhatIsLeftOfTheRequestsTime() {
        Hanging primary = Hanging.named(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(primary, fallback), limits(Map.of(UpstreamLimit.REQUEST, SHORT)), 1);

        Streamed streamed = drain(router.stream(chat(true)));

        assertThat(streamed.contents()).isEmpty();
        assertThat(streamed.error()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.errorCode()).isEqualTo("provider_timeout");
            assertThat(failure.httpStatus()).isEqualTo(504);
            assertThat(failure.getMessage()).contains("timeouts.request");
        });
        assertThat(primary.calls).hasValue(1);
        assertThat(primary.cancelled).hasValue(1);
        assertThat(fallback.calls).hasValue(0);
    }

    @Test
    void aStreamThatGoesSilentAfterItsFirstChunkEndsWithAProviderTimeoutAndDoesNotFailOver() throws InterruptedException {
        StallingAfterFirstChunk primary = new StallingAfterFirstChunk();
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        RecordingAttemptObserver attempts = new RecordingAttemptObserver();
        ResilientRouter router = resilience.chat(Routing.of(primary, fallback), limits(Map.of(UpstreamLimit.STREAM_IDLE, SHORT)), 1);

        Streamed streamed = drain(router.stream(chat(true), attempts));

        assertThat(streamed.contents()).containsExactly("Hel");
        assertThat(streamed.error()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.errorCode()).isEqualTo("provider_timeout");
            assertThat(failure.httpStatus()).isEqualTo(504);
            assertThat(failure.getMessage()).contains("timeouts.streamIdle").contains(PRIMARY);
        });
        assertThat(attempts.events()).containsExactly("start primary#1", "end primary#1 failed provider_timeout");
        assertThat(primary.cancelled).hasValue(1);
        assertThat(fallback.calls).hasValue(0);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
        await("the provider's bulkhead slot is back", () -> resilience.freeSlotsOf(PRIMARY) == BULKHEAD_SLOTS);
    }

    @Test
    void aClientThatGoesAwayCancelsTheUpstreamStreamAndNothingIsHeldAgainstTheProvider() throws InterruptedException {
        Hanging primary = Hanging.named(PRIMARY);
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(primary, new Healthy(FALLBACK)), UpstreamTimeouts.DEFAULTS, 1);

        var subscription = JdkFlowAdapter.flowPublisherToFlux(router.stream(chat(true))).subscribe();
        await("the provider is streaming", () -> primary.inFlight.get() == 1);
        subscription.dispose();

        await("the upstream stream is cancelled", () -> primary.cancelled.get() == 1);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isZero();
        await("the provider's bulkhead slot is back", () -> resilience.freeSlotsOf(PRIMARY) == BULKHEAD_SLOTS);
    }

    // ---- a stream whose cancellation is answered with a failure ----

    @Test
    void aStreamCutBeforeItsFirstChunkIsATimeoutWhateverItsCancellationIsAnsweredWith() {
        FailingWhenCancelled primary = new FailingWhenCancelled();
        Resilience resilience = new Resilience();
        RecordingAttemptObserver attempts = new RecordingAttemptObserver();
        ResilientRouter router = resilience.chat(Routing.of(primary, new Healthy(FALLBACK)), limits(Map.of(UpstreamLimit.FIRST_CHUNK, SHORT)), 1);

        Streamed streamed = drain(router.stream(chat(true), attempts));

        assertThat(streamed.contents()).containsExactly("from ", FALLBACK);
        assertThat(attempts.events()).containsExactly(
                "start primary#1", "end primary#1 failed_over provider_timeout", "start fallback#2", "end fallback#2 served");
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    void aStreamCutWhenItsRequestRanOutOfTimeIsATimeoutWhateverItsCancellationIsAnsweredWith() {
        FailingWhenCancelled primary = new FailingWhenCancelled();
        Resilience resilience = new Resilience();
        RecordingAttemptObserver attempts = new RecordingAttemptObserver();
        ResilientRouter router = resilience.chat(Routing.of(primary, new Healthy(FALLBACK)), limits(Map.of(UpstreamLimit.REQUEST, SHORT)), 1);

        Streamed streamed = drain(router.stream(chat(true), attempts));

        assertThat(streamed.error()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.errorCode()).isEqualTo("provider_timeout");
            assertThat(failure.httpStatus()).isEqualTo(504);
        });
        assertThat(attempts.events()).containsExactly("start primary#1", "end primary#1 failed provider_timeout");
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    void aStreamCutWhenItWentSilentIsATimeoutWhateverItsCancellationIsAnsweredWith() {
        FailingWhenCancelled primary = new FailingWhenCancelled(chunk("Hel"));
        Resilience resilience = new Resilience();
        RecordingAttemptObserver attempts = new RecordingAttemptObserver();
        ResilientRouter router = resilience.chat(Routing.of(primary, new Healthy(FALLBACK)), limits(Map.of(UpstreamLimit.STREAM_IDLE, SHORT)), 1);

        Streamed streamed = drain(router.stream(chat(true), attempts));

        assertThat(streamed.contents()).containsExactly("Hel");
        assertThat(streamed.error()).isInstanceOfSatisfying(ProviderStreamException.class,
                failure -> assertThat(failure.errorCode()).isEqualTo("provider_timeout"));
        assertThat(attempts.events()).containsExactly("start primary#1", "end primary#1 failed provider_timeout");
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
    }

    private static void assertAClientGoingAwayIsOnlyACancellation(ResilientRouter router, FailingWhenCancelled primary, Healthy fallback,
                                                                  Resilience resilience) {
        RecordingAttemptObserver attempts = new RecordingAttemptObserver();
        SlowReader client = new SlowReader();
        router.stream(chat(true), attempts).subscribe(client);
        client.subscription.request(1);

        client.subscription.cancel();

        assertThat(primary.cancelled).hasValue(1);
        assertThat(client.error.get()).isNull();
        assertThat(attempts.events()).containsExactly("start primary#1", "end primary#1 failed cancelled");
        assertThat(fallback.calls).as("calls to another provider").hasValue(0);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isZero();
        assertThat(resilience.freeSlotsOf(PRIMARY)).isEqualTo(BULKHEAD_SLOTS);
    }

    @Test
    void aClientThatGoesAwayIsACancellationWhateverTheProvidersStreamAnswersItWith() {
        FailingWhenCancelled primary = new FailingWhenCancelled();
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();

        assertAClientGoingAwayIsOnlyACancellation(
                resilience.chat(Routing.of(primary, fallback), UpstreamTimeouts.DEFAULTS, 0), primary, fallback, resilience);
    }

    @Test
    void onAnInjectedClockAClientThatGoesAwayIsACancellationWhateverTheProvidersStreamAnswersItWith() {
        FailingWhenCancelled primary = new FailingWhenCancelled();
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();

        assertAClientGoingAwayIsOnlyACancellation(
                resilience.chatOn(new AtomicLong(), Routing.of(primary, fallback), UpstreamTimeouts.DEFAULTS, 0), primary, fallback, resilience);
    }

    @Test
    void onAnInjectedClockAStreamJudgedTooSlowIsATimeoutWhateverItsCancellationIsAnsweredWith() {
        AtomicLong clockNanos = new AtomicLong();
        FailingWhenCancelled primary = new FailingWhenCancelled(() -> clockNanos.addAndGet(Duration.ofMinutes(6).toNanos()), chunk("late"));
        ResilientRouter router = new Resilience().chatOn(clockNanos, Routing.of(primary), UpstreamTimeouts.DEFAULTS, 0);

        Streamed streamed = drain(router.stream(chat(true)));

        assertThat(streamed.contents()).isEmpty();
        assertThat(streamed.error()).isInstanceOfSatisfying(ProviderStreamException.class,
                failure -> assertThat(failure.errorCode()).isEqualTo("provider_timeout"));
    }

    @Test
    void theTimeBetweenAskingForAStreamAndSubscribingToItIsNotTheProviders() {
        AtomicLong clockNanos = new AtomicLong();
        Healthy primary = new Healthy(PRIMARY);
        ResilientRouter router = new Resilience().chatOn(clockNanos, Routing.of(primary), UpstreamTimeouts.DEFAULTS, 0);
        Flow.Publisher<ProviderResponse.StreamChunk> stream = router.stream(chat(true));
        clockNanos.addAndGet(Duration.ofHours(1).toNanos());

        Streamed streamed = drain(stream);

        assertThat(streamed.error()).isNull();
        assertThat(streamed.contents()).containsExactly("from ", PRIMARY);
    }

    // ---- embeddings ----

    @Test
    void anEmbeddingsProviderThatNeverAnswersIsCutAtItsResponseLimitAndTheRequestFailsOver() throws InterruptedException {
        Hanging primary = Hanging.named(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        ResilientEmbeddingRouter router = resilience.embeddings(Routing.of(primary, fallback), limits(Map.of(UpstreamLimit.RESPONSE, SHORT)), 0);
        EmbeddingOutcome[] outcome = new EmbeddingOutcome[1];

        Duration took = timed(() -> outcome[0] = router.embed(new EmbeddingRequest("alias", List.of("hello"), null)));

        assertThat(took).isBetween(SHORT, Duration.ofSeconds(5));
        assertThat(outcome[0]).isInstanceOfSatisfying(EmbeddingOutcome.Success.class, success -> {
            assertThat(success.servedByProvider()).isEqualTo(FALLBACK);
            assertThat(success.failoverChain()).containsExactly(PRIMARY, FALLBACK);
        });
        await("the upstream call is cancelled", () -> primary.cancelled.get() == 1);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
        await("the provider's bulkhead slot is back", () -> resilience.freeSlotsOf(PRIMARY) == BULKHEAD_SLOTS);
    }

    @Test
    void whenTheLastEmbeddingsProviderTriedTimesOutTheClientGetsA504ProviderTimeout() {
        Hanging only = Hanging.named(PRIMARY);
        ResilientEmbeddingRouter router = new Resilience().embeddings(Routing.of(only), limits(Map.of(UpstreamLimit.RESPONSE, SHORT)), 0);

        EmbeddingOutcome outcome = router.embed(new EmbeddingRequest("alias", List.of("hello"), null));

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class, failure -> {
            assertThat(failure.error().errorCode()).isEqualTo("provider_timeout");
            assertThat(failure.error().httpStatus()).isEqualTo(504);
            assertThat(failure.error().failoverChain()).containsExactly(PRIMARY);
        });
    }

    @Test
    void onAnInjectedClockAnEmbeddingsProviderSlowerThanItsLimitTimesOutAndFailsOverWithoutAnythingSleeping() {
        AtomicLong clockNanos = new AtomicLong();
        TakingOnTheClock primary = new TakingOnTheClock(PRIMARY, clockNanos, Duration.ofMinutes(10));
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        ResilientEmbeddingRouter router = resilience.embeddingsOn(clockNanos, Routing.of(primary, fallback), UpstreamTimeouts.DEFAULTS, 0);
        EmbeddingOutcome[] outcome = new EmbeddingOutcome[1];

        Duration took = timed(() -> outcome[0] = router.embed(new EmbeddingRequest("alias", List.of("hello"), null)));

        assertThat(took).isLessThan(Duration.ofSeconds(2));
        assertThat(outcome[0]).isInstanceOfSatisfying(EmbeddingOutcome.Success.class,
                success -> assertThat(success.servedByProvider()).isEqualTo(FALLBACK));
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
    }

    // ---- a timeout is not tried again on the same provider ----

    @Test
    void aStreamThatDidNotStartInTimeIsNotAskedAgainAndTheRequestFailsOverAtOnce() {
        Hanging primary = Hanging.named(PRIMARY);
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(primary, new Healthy(FALLBACK)), limits(Map.of(UpstreamLimit.FIRST_CHUNK, SHORT)), 1);

        Streamed streamed = drain(router.stream(chat(true)));

        assertThat(streamed.contents()).containsExactly("from ", FALLBACK);
        assertThat(primary.calls).hasValue(1);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    void anEmbeddingsProviderThatTimedOutIsNotAskedAgainAndTheRequestFailsOverAtOnce() {
        Hanging primary = Hanging.named(PRIMARY);
        Resilience resilience = new Resilience();
        ResilientEmbeddingRouter router = resilience.embeddings(
                Routing.of(primary, new Healthy(FALLBACK)), limits(Map.of(UpstreamLimit.RESPONSE, SHORT)), 1);

        EmbeddingOutcome outcome = router.embed(new EmbeddingRequest("alias", List.of("hello"), null));

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Success.class,
                served -> assertThat(served.servedByProvider()).isEqualTo(FALLBACK));
        assertThat(primary.calls).hasValue(1);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isEqualTo(1);
    }

    // ---- a reader that is slow is not a provider that is silent ----

    @Test
    void aReaderThatStopsTakingChunksIsNotAProviderGoingSilent() throws InterruptedException {
        Streaming primary = new Streaming();
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(primary), limits(Map.of(UpstreamLimit.STREAM_IDLE, SHORT)), 0);
        SlowReader reader = new SlowReader();
        router.stream(chat(true)).subscribe(reader);

        reader.subscription.request(1);
        await("the first chunk arrives", () -> reader.chunks.get() == 1);
        Thread.sleep(SHORT.multipliedBy(3));

        assertThat(reader.error.get()).isNull();
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isZero();
        reader.subscription.request(Long.MAX_VALUE);
        await("the rest of the stream arrives", reader.completed::get);
        assertThat(reader.chunks).hasValue(Streaming.CHUNKS);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isZero();
    }

    @Test
    void aReaderThatHasNotAskedForTheFirstChunkYetIsNotAProviderThatDidNotStart() throws InterruptedException {
        Streaming primary = new Streaming();
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(primary, fallback), limits(Map.of(UpstreamLimit.FIRST_CHUNK, SHORT)), 0);
        SlowReader reader = new SlowReader();
        router.stream(chat(true)).subscribe(reader);

        Thread.sleep(SHORT.multipliedBy(3));
        reader.subscription.request(Long.MAX_VALUE);

        await("the stream arrives", reader.completed::get);
        assertThat(reader.chunks).hasValue(Streaming.CHUNKS);
        assertThat(fallback.calls).hasValue(0);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isZero();
    }

    // ---- a caller that has been interrupted ----

    @Test
    void aCallerThatIsAlreadyInterruptedIsToldTheRequestWasCancelledAndNoProviderIsCalled() {
        Healthy primary = new Healthy(PRIMARY);
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(primary, new Healthy(FALLBACK)), UpstreamTimeouts.DEFAULTS, 1);
        ProviderResponse response;
        boolean stillInterrupted;

        Thread.currentThread().interrupt();
        try {
            response = router.complete(chat(false));
        } finally {
            stillInterrupted = Thread.interrupted();
        }

        assertThat(response).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                error -> assertCancelledAndNothingHeldAgainst(PRIMARY, resilience, error));
        assertThat(primary.calls).hasValue(0);
        assertThat(stillInterrupted).as("the caller is still interrupted").isTrue();
    }

    @Test
    void anEmbeddingsCallerThatIsAlreadyInterruptedIsToldTheRequestWasCancelledAndNoProviderIsCalled() {
        Healthy primary = new Healthy(PRIMARY);
        Resilience resilience = new Resilience();
        ResilientEmbeddingRouter router = resilience.embeddings(Routing.of(primary, new Healthy(FALLBACK)), UpstreamTimeouts.DEFAULTS, 1);
        EmbeddingOutcome outcome;
        boolean stillInterrupted;

        Thread.currentThread().interrupt();
        try {
            outcome = router.embed(new EmbeddingRequest("alias", List.of("hello"), null));
        } finally {
            stillInterrupted = Thread.interrupted();
        }

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class,
                failed -> assertCancelledAndNothingHeldAgainst(PRIMARY, resilience, failed.error()));
        assertThat(primary.calls).hasValue(0);
        assertThat(stillInterrupted).as("the caller is still interrupted").isTrue();
    }

    @Test
    void aStreamAskedForByACallerThatIsAlreadyInterruptedEndsAsCancelledAndNoProviderIsCalled() {
        Healthy primary = new Healthy(PRIMARY);
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(primary, new Healthy(FALLBACK)), UpstreamTimeouts.DEFAULTS, 1);
        Flow.Publisher<ProviderResponse.StreamChunk> stream;
        boolean stillInterrupted;

        Thread.currentThread().interrupt();
        try {
            stream = router.stream(chat(true));
        } finally {
            stillInterrupted = Thread.interrupted();
        }
        Streamed streamed = drain(stream);

        assertThat(streamed.contents()).isEmpty();
        assertThat(streamed.error()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.errorCode()).isEqualTo("request_cancelled");
            assertThat(failure.httpStatus()).isEqualTo(499);
        });
        assertThat(primary.calls).hasValue(0);
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isZero();
        assertThat(resilience.freeSlotsOf(PRIMARY)).isEqualTo(BULKHEAD_SLOTS);
        assertThat(stillInterrupted).as("the caller is still interrupted").isTrue();
    }

    @Test
    void aStreamsCallerInterruptedJustBeforeItsBulkheadSlotIsTakenEndsAsCancelledAndNoProviderIsCalled() {
        Healthy primary = new Healthy(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        RecordingAttemptObserver attempts = new RecordingAttemptObserver();
        ResilientRouter router = resilience.chat(new InterruptingTheCallerOnceItsWalkHasBegun(Routing.of(primary, fallback)),
                UpstreamTimeouts.DEFAULTS, 1);
        Flow.Publisher<ProviderResponse.StreamChunk> stream = router.stream(chat(true), attempts);
        java.util.concurrent.atomic.AtomicReference<Throwable> ended = new java.util.concurrent.atomic.AtomicReference<>();
        List<String> contents = new CopyOnWriteArrayList<>();
        boolean stillInterrupted;

        try {
            JdkFlowAdapter.flowPublisherToFlux(stream).subscribe(chunk -> contents.add(chunk.deltaContent()), ended::set);
        } finally {
            stillInterrupted = Thread.interrupted();
        }
        Streamed streamed = new Streamed(contents, ended.get());

        assertThat(streamed.contents()).isEmpty();
        assertThat(streamed.error()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.errorCode()).isEqualTo("request_cancelled");
            assertThat(failure.httpStatus()).isEqualTo(499);
        });
        assertThat(((AttributedStream) stream).attribution()).hasValueSatisfying(settled -> {
            assertThat(settled.servedByProvider()).isNull();
            assertThat(settled.upstreamAttempts()).isZero();
        });
        assertThat(primary.calls).hasValue(0);
        assertThat(fallback.calls).hasValue(0);
        assertThat(attempts.events()).isEmpty();
        assertThat(resilience.breakerOf(PRIMARY).getNumberOfFailedCalls()).isZero();
        assertThat(resilience.freeSlotsOf(PRIMARY)).isEqualTo(BULKHEAD_SLOTS);
        assertThat(resilience.freeSlotsOf(FALLBACK)).isEqualTo(BULKHEAD_SLOTS);
        assertThat(stillInterrupted).as("the caller is still interrupted").isTrue();
    }

    @Test
    void aCallerInterruptedWhileWaitingToRetryIsToldAtOnceThatTheRequestWasCancelled() throws Exception {
        Unavailable primary = new Unavailable(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        ResilientRouter router = resilience.chat(Routing.of(primary, fallback), UpstreamTimeouts.DEFAULTS, 1, waiting(Duration.ofSeconds(30)));
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<ProviderResponse> call = threads.submit(() -> router.complete(chat(false)));
            await("the provider has failed once", () -> primary.calls.get() == 1);
            Thread.sleep(50);

            call.cancel(true);
        }

        assertThat(primary.calls).hasValue(1);
        assertThat(fallback.calls).hasValue(0);
    }

    @Test
    void aCallerInterruptedWhileWaitingToRetryGetsACancelledRequestAndNotAnException() throws Exception {
        Unavailable primary = new Unavailable(PRIMARY);
        Resilience resilience = new Resilience();
        ResilientRouter chat = resilience.chat(Routing.of(primary, new Healthy(FALLBACK)), UpstreamTimeouts.DEFAULTS, 1, waiting(Duration.ofSeconds(30)));
        ResilientEmbeddingRouter embeddings = resilience.embeddings(
                Routing.of(primary, new Healthy(FALLBACK)), UpstreamTimeouts.DEFAULTS, 1, waiting(Duration.ofSeconds(30)));
        ProviderResponse[] response = new ProviderResponse[1];
        EmbeddingOutcome[] outcome = new EmbeddingOutcome[1];

        Thread chatCaller = Thread.ofVirtual().start(() -> response[0] = chat.complete(chat(false)));
        await("the provider has failed once", () -> primary.calls.get() == 1);
        Thread.sleep(50);
        chatCaller.interrupt();
        chatCaller.join(WELL_WITHIN_A_TEST);
        Thread embeddingsCaller = Thread.ofVirtual().start(() -> outcome[0] = embeddings.embed(new EmbeddingRequest("alias", List.of("hello"), null)));
        await("the provider has failed again", () -> primary.calls.get() == 2);
        Thread.sleep(50);
        embeddingsCaller.interrupt();
        embeddingsCaller.join(WELL_WITHIN_A_TEST);

        assertThat(response[0]).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.errorCode()).isEqualTo("request_cancelled");
            assertThat(error.httpStatus()).isEqualTo(499);
        });
        assertThat(outcome[0]).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class, failed -> {
            assertThat(failed.error().errorCode()).isEqualTo("request_cancelled");
            assertThat(failed.error().httpStatus()).isEqualTo(499);
        });
        assertThat(primary.calls).hasValue(2);
    }

    // ---- the wait before a retry is part of the request's time ----

    @Test
    void theWaitBeforeARetryComesOutOfTheRequestsTime() {
        Unavailable primary = new Unavailable(PRIMARY);
        Resilience resilience = new Resilience();
        Routing routing = Routing.of(primary).routeLimits(Map.of(UpstreamLimit.REQUEST, Duration.ofMillis(400)));
        ResilientRouter router = resilience.chat(routing, UpstreamTimeouts.DEFAULTS, 5, waiting(Duration.ofMillis(150)));

        router.complete(chat(false));

        assertThat(primary.calls).as("two waits of 150ms fit into 400ms, a third does not").hasValue(3);
    }

    @Test
    void theWaitBeforeAStreamIsRetriedComesOutOfTheRequestsTime() {
        Unavailable primary = new Unavailable(PRIMARY);
        Resilience resilience = new Resilience();
        Routing routing = Routing.of(primary).routeLimits(Map.of(UpstreamLimit.REQUEST, Duration.ofMillis(400)));
        ResilientRouter router = resilience.chat(routing, UpstreamTimeouts.DEFAULTS, 5, waiting(Duration.ofMillis(150)));

        drain(router.stream(chat(true)));

        assertThat(primary.calls).as("two waits of 150ms fit into 400ms, a third does not").hasValue(3);
    }

    @Test
    void theWaitBeforeAnEmbeddingsRetryComesOutOfTheRequestsTime() {
        Unavailable primary = new Unavailable(PRIMARY);
        Resilience resilience = new Resilience();
        Routing routing = Routing.of(primary).routeLimits(Map.of(UpstreamLimit.REQUEST, Duration.ofMillis(400)));
        ResilientEmbeddingRouter router = resilience.embeddings(routing, UpstreamTimeouts.DEFAULTS, 5, waiting(Duration.ofMillis(150)));

        router.embed(new EmbeddingRequest("alias", List.of("hello"), null));

        assertThat(primary.calls).as("two waits of 150ms fit into 400ms, a third does not").hasValue(3);
    }

    @Test
    void aWaitThatWouldOutlastTheRequestsTimeIsSkippedAndTheNextProviderIsTriedAtOnce() {
        Unavailable primary = new Unavailable(PRIMARY);
        Healthy fallback = new Healthy(FALLBACK);
        Resilience resilience = new Resilience();
        Routing routing = Routing.of(primary, fallback).routeLimits(Map.of(UpstreamLimit.REQUEST, Duration.ofMillis(300)));
        ResilientRouter router = resilience.chat(routing, UpstreamTimeouts.DEFAULTS, 3, waiting(Duration.ofSeconds(30)));
        ProviderResponse[] response = new ProviderResponse[1];

        Duration took = timed(() -> response[0] = router.complete(chat(false)));

        assertThat(response[0]).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                served -> assertThat(served.servedByProvider()).isEqualTo(FALLBACK));
        assertThat(primary.calls).hasValue(1);
        assertThat(took).isLessThan(Duration.ofSeconds(10));
    }

    // ---- a call that was cut was still a call ----

    @Test
    void anAttemptCutAtItsLimitCountsAsAnUpstreamAttemptOnAllThreeCalls() {
        UpstreamTimeouts cutSoon = limits(Map.of(UpstreamLimit.RESPONSE, SHORT, UpstreamLimit.FIRST_CHUNK, SHORT));

        ProviderResponse chat = new Resilience().chat(Routing.of(Hanging.named(PRIMARY), new Healthy(FALLBACK)), cutSoon, 1)
                .complete(chat(false));
        Flow.Publisher<ProviderResponse.StreamChunk> stream = new Resilience()
                .chat(Routing.of(Hanging.named(PRIMARY), new Healthy(FALLBACK)), cutSoon, 1).stream(chat(true));
        drain(stream);
        EmbeddingOutcome embedded = new Resilience().embeddings(Routing.of(Hanging.named(PRIMARY), new Healthy(FALLBACK)), cutSoon, 1)
                .embed(new EmbeddingRequest("alias", List.of("hello"), null));
        ProviderResponse nobodyAnswered = new Resilience().chat(Routing.of(Hanging.named(PRIMARY)), cutSoon, 1).complete(chat(false));

        assertThat(chat).isInstanceOfSatisfying(ProviderResponse.Completion.class, served -> {
            assertThat(served.upstreamAttempts()).as("one call that was cut, one that answered").isEqualTo(2);
            assertThat(served.attemptCount()).as("tries on the provider that answered").isEqualTo(1);
        });
        assertThat(((com.aether.gateway.core.domain.AttributedStream) stream).attribution().orElseThrow().upstreamAttempts()).isEqualTo(2);
        assertThat(embedded).isInstanceOfSatisfying(EmbeddingOutcome.Success.class,
                served -> assertThat(served.upstreamAttempts()).isEqualTo(2));
        assertThat(nobodyAnswered).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.errorCode()).isEqualTo("provider_timeout");
            assertThat(error.upstreamAttempts()).isEqualTo(1);
        });
    }
}
