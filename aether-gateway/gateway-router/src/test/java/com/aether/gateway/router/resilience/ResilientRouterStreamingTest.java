package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EndedBy;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.ToolsNotSupportedException;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class ResilientRouterStreamingTest {

    private static final int MAX_RETRIES_PER_PROVIDER = 1;

    private static ProviderResponse.StreamChunk chunk(String content) {
        return new ProviderResponse.StreamChunk("s", 0, content, false);
    }

    private static Flux<ProviderResponse.StreamChunk> serving(String... contents) {
        return Flux.fromArray(contents).map(ResilientRouterStreamingTest::chunk);
    }

    private static Flux<ProviderResponse.StreamChunk> failing(int status, boolean retryable) {
        return Flux.error(new ProviderStreamException(status, "provider_error", status + " from upstream", retryable));
    }

    private static final class StreamingAdapter implements ProviderAdapter {
        private final String name;
        private final Supplier<Flux<ProviderResponse.StreamChunk>> streams;
        private final AtomicInteger streamInvocations = new AtomicInteger();

        StreamingAdapter(String name, Supplier<Flux<ProviderResponse.StreamChunk>> streams) {
            this.name = name;
            this.streams = streams;
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException("streaming-only fake");
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            streamInvocations.incrementAndGet();
            return JdkFlowAdapter.publisherToFlowPublisher(streams.get());
        }
    }

    private record Outcome(List<String> contents, Throwable error) {
    }

    private static Outcome drain(Flow.Publisher<ProviderResponse.StreamChunk> publisher) {
        List<String> contents = new CopyOnWriteArrayList<>();
        Throwable[] error = new Throwable[1];
        JdkFlowAdapter.flowPublisherToFlux(publisher)
                .doOnNext(c -> contents.add(c.deltaContent()))
                .onErrorResume(e -> {
                    error[0] = e;
                    return Flux.empty();
                })
                .blockLast(Duration.ofSeconds(5));
        return new Outcome(List.copyOf(contents), error[0]);
    }

    private static final RouteConfig PRIMARY_THEN_FALLBACK = new RouteConfig("mock", List.of(
            new ChainMember("mock-primary", "mock", 100),
            new ChainMember("mock-fallback", "mock", null)));

    private static ChatCompletionRequest streamingRequest() {
        return new ChatCompletionRequest("mock", List.of(new ChatMessage("user", "hi")), true);
    }

    private static ResilientRouter router(
            Map<String, ProviderAdapter> adapters, CircuitBreakerRegistry breakers, BulkheadRegistry bulkheads) {
        RoutingSource source = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return alias.equals(PRIMARY_THEN_FALLBACK.alias()) ? Optional.of(PRIMARY_THEN_FALLBACK) : Optional.empty();
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Optional.ofNullable(adapters.get(providerName));
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of(PRIMARY_THEN_FALLBACK.alias(), PRIMARY_THEN_FALLBACK);
            }
        };
        return new ResilientRouter(source, breakers, bulkheads, new RetryBackoff(1, 5),
                MAX_RETRIES_PER_PROVIDER, Duration.ofSeconds(5), null);
    }

    private static ResilientRouter router(StreamingAdapter primary, StreamingAdapter fallback) {
        return router(primary, fallback, CircuitBreakerRegistry.ofDefaults());
    }

    private static ResilientRouter router(StreamingAdapter primary, StreamingAdapter fallback, CircuitBreakerRegistry breakers) {
        return router(Map.of("mock-primary", primary, "mock-fallback", fallback), breakers, BulkheadRegistry.ofDefaults());
    }

    private static StreamAttribution attributionOf(Flow.Publisher<ProviderResponse.StreamChunk> publisher) {
        assertThat(publisher).isInstanceOf(AttributedStream.class);
        return ((AttributedStream) publisher).attribution().orElseThrow();
    }

    @Test
    void failsOverToTheFallbackWhenThePrimaryFailsRetryablyBeforeItsFirstChunk() {
        var primary = new StreamingAdapter("mock-primary", () -> failing(503, true));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("Hel", "lo"));

        Outcome outcome = drain(router(primary, fallback).stream(streamingRequest()));

        assertThat(outcome.error()).isNull();
        assertThat(outcome.contents()).containsExactly("Hel", "lo");
        assertThat(primary.streamInvocations.get()).isEqualTo(MAX_RETRIES_PER_PROVIDER + 1);
        assertThat(fallback.streamInvocations.get()).isEqualTo(1);
    }

    @Test
    void failsOverWhenThePrimaryIsUnreachable() {
        var primary = new StreamingAdapter("mock-primary", () -> Flux.error(
                new ProviderStreamException(502, "provider_unreachable", "Connection refused", true)));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("ok"));

        Outcome outcome = drain(router(primary, fallback).stream(streamingRequest()));

        assertThat(outcome.contents()).containsExactly("ok");
    }

    @Test
    void retriesThePrimaryBeforeFailingOverWhenItRecovers() {
        var calls = new AtomicInteger();
        var primary = new StreamingAdapter("mock-primary",
                () -> calls.getAndIncrement() == 0 ? failing(429, true) : serving("primary"));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));

        Outcome outcome = drain(router(primary, fallback).stream(streamingRequest()));

        assertThat(outcome.contents()).containsExactly("primary");
        assertThat(fallback.streamInvocations.get()).isZero();
    }

    @Test
    void returnsATerminalErrorImmediatelyWithoutRetryingOrFailingOver() {
        var primary = new StreamingAdapter("mock-primary", () -> failing(400, false));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));

        Outcome outcome = drain(router(primary, fallback).stream(streamingRequest()));

        assertThat(outcome.error()).isInstanceOfSatisfying(ProviderStreamException.class,
                failure -> assertThat(failure.httpStatus()).isEqualTo(400));
        assertThat(primary.streamInvocations.get()).isEqualTo(1);
        assertThat(fallback.streamInvocations.get()).isZero();
    }

    @Test
    void staysOnTheProviderOnceAChunkHasBeenEmitted() {
        var primary = new StreamingAdapter("mock-primary", () -> serving("Hel").concatWith(failing(503, true)));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));

        Outcome outcome = drain(router(primary, fallback).stream(streamingRequest()));

        assertThat(outcome.contents()).containsExactly("Hel");
        assertThat(outcome.error()).isInstanceOfSatisfying(ProviderStreamException.class,
                failure -> assertThat(failure.httpStatus()).isEqualTo(503));
        assertThat(primary.streamInvocations.get()).isEqualTo(1);
        assertThat(fallback.streamInvocations.get()).isZero();
    }

    @Test
    void skipsAMemberWhoseBreakerIsOpen() {
        var breakers = CircuitBreakerRegistry.ofDefaults();
        breakers.circuitBreaker("mock-primary:mock").transitionToOpenState();
        var primary = new StreamingAdapter("mock-primary", () -> serving("primary"));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));

        Outcome outcome = drain(router(primary, fallback, breakers).stream(streamingRequest()));

        assertThat(outcome.contents()).containsExactly("fallback");
        assertThat(primary.streamInvocations.get()).isZero();
    }

    @Test
    void skipsAMemberWhoseBulkheadIsFull() {
        var bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).maxWaitDuration(Duration.ZERO).build());
        bulkheads.bulkhead("mock-primary").tryAcquirePermission();
        var primary = new StreamingAdapter("mock-primary", () -> serving("primary"));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));

        Outcome outcome = drain(router(Map.of("mock-primary", primary, "mock-fallback", fallback),
                CircuitBreakerRegistry.ofDefaults(), bulkheads).stream(streamingRequest()));

        assertThat(outcome.contents()).containsExactly("fallback");
        assertThat(primary.streamInvocations.get()).isZero();
    }

    @Test
    void releasesTheBulkheadOnceTheStreamEnds() {
        var bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).maxWaitDuration(Duration.ZERO).build());
        var primary = new StreamingAdapter("mock-primary", () -> serving("primary"));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));
        var router = router(Map.of("mock-primary", primary, "mock-fallback", fallback), CircuitBreakerRegistry.ofDefaults(), bulkheads);

        drain(router.stream(streamingRequest()));
        Outcome second = drain(router.stream(streamingRequest()));

        assertThat(second.contents()).containsExactly("primary");
    }

    @Test
    void givesBackTheBulkheadAndBreakerPermissionWhenTheClientCancelsBeforeTheFirstChunk() {
        var bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).maxWaitDuration(Duration.ZERO).build());
        var breakers = CircuitBreakerRegistry.of(io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.custom()
                .permittedNumberOfCallsInHalfOpenState(1)
                .build());
        breakers.circuitBreaker("mock-primary:mock").transitionToOpenState();
        breakers.circuitBreaker("mock-primary:mock").transitionToHalfOpenState();
        var calls = new AtomicInteger();
        var primary = new StreamingAdapter("mock-primary",
                () -> calls.getAndIncrement() == 0 ? Flux.never() : serving("primary"));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));
        var router = router(Map.of("mock-primary", primary, "mock-fallback", fallback), breakers, bulkheads);

        JdkFlowAdapter.flowPublisherToFlux(router.stream(streamingRequest())).subscribe().dispose();
        Outcome second = drain(router.stream(streamingRequest()));

        assertThat(second.contents()).containsExactly("primary");
    }

    @Test
    void surfacesTheAllProvidersUnavailableErrorWhenEveryMemberFails() {
        var primary = new StreamingAdapter("mock-primary", () -> failing(503, true));
        var fallback = new StreamingAdapter("mock-fallback", () -> failing(500, true));

        var publisher = router(primary, fallback).stream(streamingRequest());
        Outcome outcome = drain(publisher);

        assertThat(outcome.error()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.httpStatus()).isEqualTo(502);
            assertThat(failure.errorCode()).isEqualTo("no_healthy_provider");
            assertThat(failure.getMessage()).contains("mock-primary", "mock-fallback");
        });
        assertThat(attributionOf(publisher)).isEqualTo(new StreamAttribution(null, 2, List.of("mock-primary", "mock-fallback"), 4,
                Optional.of(new EndedBy("mock-fallback", "mock"))));
    }

    @Test
    void answersAnUnknownRouteWithATerminalError() {
        var primary = new StreamingAdapter("mock-primary", () -> serving("primary"));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));

        Outcome outcome = drain(router(primary, fallback).stream(
                new ChatCompletionRequest("no-such-model", List.of(new ChatMessage("user", "hi")), true)));

        assertThat(outcome.error()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.httpStatus()).isEqualTo(400);
            assertThat(failure.errorCode()).isEqualTo("unknown_route");
        });
    }

    @Test
    void attributesAFailedOverStreamToTheProviderThatServedIt() {
        var primary = new StreamingAdapter("mock-primary", () -> failing(503, true));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("ok"));

        var publisher = router(primary, fallback).stream(streamingRequest());
        drain(publisher);

        assertThat(attributionOf(publisher)).isEqualTo(new StreamAttribution("mock-fallback", 1, List.of("mock-primary", "mock-fallback"), 3, "mock", Optional.empty(), false));
    }

    @Test
    void attributionIsKnownByTheTimeTheFirstChunkArrives() {
        var primary = new StreamingAdapter("mock-primary", () -> failing(503, true));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("a", "b"));
        var publisher = router(primary, fallback).stream(streamingRequest());

        List<Optional<StreamAttribution>> seenAtFirstChunk = new CopyOnWriteArrayList<>();
        JdkFlowAdapter.flowPublisherToFlux(publisher)
                .take(1)
                .doOnNext(c -> seenAtFirstChunk.add(((AttributedStream) publisher).attribution()))
                .blockLast(Duration.ofSeconds(5));

        assertThat(seenAtFirstChunk).singleElement()
                .isEqualTo(Optional.of(new StreamAttribution("mock-fallback", 1, List.of("mock-primary", "mock-fallback"), 3, "mock", Optional.empty(), false)));
    }

    @Test
    void recordsABreakerFailureForEachRetryableFailureBeforeTheFirstChunk() {
        var breakers = CircuitBreakerRegistry.ofDefaults();
        var primary = new StreamingAdapter("mock-primary", () -> failing(503, true));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("ok"));

        drain(router(primary, fallback, breakers).stream(streamingRequest()));

        CircuitBreaker.Metrics primaryMetrics = breakers.circuitBreaker("mock-primary:mock").getMetrics();
        CircuitBreaker.Metrics fallbackMetrics = breakers.circuitBreaker("mock-fallback:mock").getMetrics();
        assertThat(primaryMetrics.getNumberOfFailedCalls()).isEqualTo(MAX_RETRIES_PER_PROVIDER + 1);
        assertThat(fallbackMetrics.getNumberOfSuccessfulCalls()).isEqualTo(1);
        assertThat(fallbackMetrics.getNumberOfFailedCalls()).isZero();
    }

    @Test
    void aStreamLostAfterItsFirstChunkCountsAgainstTheBreakerEvenThoughItCannotFailOver() {
        var breakers = CircuitBreakerRegistry.ofDefaults();
        var primary = new StreamingAdapter("mock-primary", () -> serving("Hel").concatWith(Flux.error(
                new ProviderStreamException(502, "provider_connection_lost", "connection closed mid-stream", true))));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));

        Outcome outcome = drain(router(primary, fallback, breakers).stream(streamingRequest()));

        assertThat(outcome.contents()).containsExactly("Hel");
        assertThat(outcome.error()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.httpStatus()).isEqualTo(502);
            assertThat(failure.errorCode()).isEqualTo("provider_connection_lost");
        });
        assertThat(fallback.streamInvocations.get()).isZero();
        assertThat(breakers.circuitBreaker("mock-primary:mock").getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    void aServerErrorAfterTheFirstChunkCountsAgainstTheBreakerWhateverTheAdapterFlagged() {
        var breakers = CircuitBreakerRegistry.ofDefaults();
        var primary = new StreamingAdapter("mock-primary", () -> serving("Hel").concatWith(failing(500, false)));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));

        drain(router(primary, fallback, breakers).stream(streamingRequest()));

        assertThat(breakers.circuitBreaker("mock-primary:mock").getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    void aTerminalFailureAfterTheFirstChunkDoesNotCountAgainstTheBreaker() {
        var breakers = CircuitBreakerRegistry.ofDefaults();
        var primary = new StreamingAdapter("mock-primary", () -> serving("Hel").concatWith(failing(400, false)));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));

        drain(router(primary, fallback, breakers).stream(streamingRequest()));

        CircuitBreaker.Metrics metrics = breakers.circuitBreaker("mock-primary:mock").getMetrics();
        assertThat(metrics.getNumberOfSuccessfulCalls()).isEqualTo(1);
        assertThat(metrics.getNumberOfFailedCalls()).isZero();
    }

    @Test
    void providersWhoseStreamsKeepDyingPartWayOpenTheBreaker() {
        var breakers = CircuitBreakerRegistry.of(io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.custom()
                .slidingWindowSize(4)
                .minimumNumberOfCalls(4)
                .failureRateThreshold(50)
                .build());
        var primary = new StreamingAdapter("mock-primary", () -> serving("Hel").concatWith(Flux.error(
                new ProviderStreamException(502, "provider_connection_lost", "connection closed mid-stream", true))));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("ok"));
        var router = router(primary, fallback, breakers);

        drain(router.stream(streamingRequest()));
        drain(router.stream(streamingRequest()));
        Outcome outcome = drain(router.stream(streamingRequest()));

        assertThat(breakers.circuitBreaker("mock-primary:mock").getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(outcome.contents()).containsExactly("ok");
        assertThat(primary.streamInvocations.get()).isEqualTo(2);
    }

    @Test
    void theBreakerOpensAfterRepeatedStreamingFailuresAndThePrimaryIsThenSkipped() {
        var breakers = CircuitBreakerRegistry.of(io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.custom()
                .slidingWindowSize(4)
                .minimumNumberOfCalls(4)
                .failureRateThreshold(50)
                .build());
        var primary = new StreamingAdapter("mock-primary", () -> failing(503, true));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("ok"));
        var router = router(primary, fallback, breakers);

        drain(router.stream(streamingRequest()));
        drain(router.stream(streamingRequest()));
        int invocationsWhenOpen = primary.streamInvocations.get();
        Outcome outcome = drain(router.stream(streamingRequest()));

        assertThat(breakers.circuitBreaker("mock-primary:mock").getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(outcome.contents()).containsExactly("ok");
        assertThat(primary.streamInvocations.get()).isEqualTo(invocationsWhenOpen);
    }

    @Test
    void reportsEachStreamingAttemptAsItStartsAndEndsAcrossAFailover() {
        var primary = new StreamingAdapter("mock-primary", () -> failing(503, true));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("Hel", "lo"));
        var attempts = new RecordingAttemptObserver();

        drain(router(primary, fallback).stream(streamingRequest(), attempts));

        assertThat(attempts.events()).containsExactly(
                "start mock-primary#1", "end mock-primary#1 failed_over provider_error",
                "start mock-primary#2", "end mock-primary#2 failed_over provider_error",
                "start mock-fallback#3", "end mock-fallback#3 served");
    }

    @Test
    void reportsATerminalStreamingFailureAsAFailedAttempt() {
        var primary = new StreamingAdapter("mock-primary", () -> failing(400, false));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));
        var attempts = new RecordingAttemptObserver();

        drain(router(primary, fallback).stream(streamingRequest(), attempts));

        assertThat(attempts.events()).containsExactly("start mock-primary#1", "end mock-primary#1 failed provider_error");
    }

    @Test
    void reportsAFailureAfterTheFirstChunkAsAFailedAttempt() {
        var primary = new StreamingAdapter("mock-primary", () -> serving("Hel").concatWith(failing(503, true)));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));
        var attempts = new RecordingAttemptObserver();

        drain(router(primary, fallback).stream(streamingRequest(), attempts));

        assertThat(attempts.events()).containsExactly("start mock-primary#1", "end mock-primary#1 failed provider_error");
    }

    // ---- a stream is a call only once it is subscribed to ----

    private static CircuitBreakerRegistry breakersWithOneProbe() {
        return CircuitBreakerRegistry.of(io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.custom()
                .permittedNumberOfCallsInHalfOpenState(1).build());
    }

    @Test
    void aStreamNobodySubscribesToTakesNothingAndCallsNoProvider() {
        var primary = new StreamingAdapter("mock-primary", () -> serving("hi"));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("hi"));
        var breakers = breakersWithOneProbe();
        var bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(2).build());
        var router = router(Map.of("mock-primary", primary, "mock-fallback", fallback), breakers, bulkheads);
        breakers.circuitBreaker("mock-primary:mock").transitionToOpenState();
        breakers.circuitBreaker("mock-primary:mock").transitionToHalfOpenState();
        var attempts = new RecordingAttemptObserver();

        var dropped = java.util.stream.Stream.generate(() -> router.stream(streamingRequest(), attempts)).limit(10).toList();

        assertThat(dropped).allSatisfy(stream -> assertThat(((AttributedStream) stream).attribution()).isEmpty());
        assertThat(bulkheads.bulkhead("mock-primary").getMetrics().getAvailableConcurrentCalls()).isEqualTo(2);
        assertThat(primary.streamInvocations).hasValue(0);
        assertThat(attempts.events()).isEmpty();
        assertThat(drain(router.stream(streamingRequest())).contents()).as("the half-open breaker's one probe is still to be had").containsExactly("hi");
        assertThat(primary.streamInvocations).hasValue(1);
    }

    @Test
    void everySubscriptionIsACallOfItsOwnThatTakesASlotAndGivesItBack() {
        var primary = new StreamingAdapter("mock-primary", () -> serving("hi"));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("hi"));
        var bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).build());
        var stream = router(Map.of("mock-primary", primary, "mock-fallback", fallback), CircuitBreakerRegistry.ofDefaults(), bulkheads)
                .stream(streamingRequest());

        for (int subscription = 1; subscription <= 3; subscription++) {
            assertThat(drain(stream).contents()).containsExactly("hi");
            assertThat(primary.streamInvocations).hasValue(subscription);
            assertThat(attributionOf(stream).upstreamAttempts()).isEqualTo(1);
            assertThat(bulkheads.bulkhead("mock-primary").getMetrics().getAvailableConcurrentCalls()).isEqualTo(1);
        }
        assertThat(fallback.streamInvocations).hasValue(0);
    }

    @Test
    void anAdapterThatRefusesByThrowingFailsTheSubscriptionAndGivesItsSlotBack() {
        for (Throwable refusal : List.of(new IllegalArgumentException("no tools"), new AssertionError("not scripted"))) {
            var primary = new StreamingAdapter("mock-primary", () -> {
                if (refusal instanceof Error error) {
                    throw error;
                }
                throw (RuntimeException) refusal;
            });
            var fallback = new StreamingAdapter("mock-fallback", () -> serving("hi"));
            var bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).build());
            var attempts = new RecordingAttemptObserver();
            var stream = router(Map.of("mock-primary", primary, "mock-fallback", fallback), CircuitBreakerRegistry.ofDefaults(), bulkheads)
                    .stream(streamingRequest(), attempts);

            Outcome outcome = drain(stream);

            assertThat(outcome.error()).isSameAs(refusal);
            assertThat(attributionOf(stream).upstreamAttempts()).isEqualTo(1);
            assertThat(attempts.events()).hasSize(2);
            assertThat(fallback.streamInvocations).hasValue(0);
            assertThat(bulkheads.bulkhead("mock-primary").getMetrics().getAvailableConcurrentCalls()).isEqualTo(1);
        }
    }

    @Test
    void aProviderWhoseStreamsAlwaysFailByThrowingOpensItsCircuit() {
        var primary = new StreamingAdapter("mock-primary", () -> {
            throw new IllegalStateException("bug");
        });
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));
        var breakers = CircuitBreakerRegistry.of(io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.custom()
                .slidingWindowSize(3).minimumNumberOfCalls(3).build());
        var router = router(primary, fallback, breakers);

        for (int request = 1; request <= 3; request++) {
            assertThat(drain(router.stream(streamingRequest())).error()).hasMessage("bug");
        }

        assertThat(breakers.circuitBreaker("mock-primary:mock").getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(drain(router.stream(streamingRequest())).contents()).containsExactly("fallback");
    }

    @Test
    void anAdapterThatThrowsBecauseItsCallerWasInterruptedIsNotHeldAgainstItsProvider() {
        var primary = new StreamingAdapter("mock-primary", () -> {
            Thread.currentThread().interrupt();
            throw new CancellationException("given up on");
        });
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));
        var breakers = CircuitBreakerRegistry.ofDefaults();
        var bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).build());
        var attempts = new RecordingAttemptObserver();
        var stream = router(Map.of("mock-primary", primary, "mock-fallback", fallback), breakers, bulkheads).stream(streamingRequest(), attempts);
        Throwable[] error = new Throwable[1];
        boolean stillInterrupted;

        try {
            JdkFlowAdapter.flowPublisherToFlux(stream).subscribe(chunk -> { }, failure -> error[0] = failure);
        } finally {
            stillInterrupted = Thread.interrupted();
        }

        assertThat(error[0]).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.errorCode()).isEqualTo("request_cancelled");
            assertThat(failure.httpStatus()).isEqualTo(499);
        });
        assertThat(stillInterrupted).as("the caller is still interrupted").isTrue();
        assertThat(attributionOf(stream).upstreamAttempts()).isEqualTo(1);
        assertThat(attempts.events()).containsExactly("start mock-primary#1", "end mock-primary#1 failed cancelled");
        assertThat(fallback.streamInvocations).hasValue(0);
        assertThat(breakers.circuitBreaker("mock-primary:mock").getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(bulkheads.bulkhead("mock-primary").getMetrics().getAvailableConcurrentCalls()).isEqualTo(1);
    }

    @Test
    void aReaderThatGivesUpBetweenTwoProvidersIsToldOfEveryCallThatWasMade() {
        var primary = new StreamingAdapter("mock-primary", () -> Flux.error(UpstreamFailure.credentialsRefused(401).asStreamException()));
        var fallback = new StreamingAdapter("mock-fallback", () -> serving("fallback"));
        var breakers = breakersWithOneProbe();
        breakers.circuitBreaker("mock-fallback:mock").transitionToOpenState();
        breakers.circuitBreaker("mock-fallback:mock").transitionToHalfOpenState();
        var bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).build());
        var reader = new BaseSubscriber<ProviderResponse.StreamChunk>() {
        };
        // The first provider has failed and is not asked again; the next one has not been called yet.
        ProviderAttemptObserver givingUp = attempt -> outcome -> reader.cancel();
        var stream = router(Map.of("mock-primary", primary, "mock-fallback", fallback), breakers, bulkheads).stream(streamingRequest(), givingUp);

        JdkFlowAdapter.flowPublisherToFlux(stream).subscribe(reader);

        assertThat(primary.streamInvocations).hasValue(1);
        assertThat(fallback.streamInvocations).hasValue(0);
        assertThat(attributionOf(stream).upstreamAttempts()).isEqualTo(1);
        assertThat(bulkheads.bulkhead("mock-fallback").getMetrics().getAvailableConcurrentCalls()).isEqualTo(1);
        assertThat(breakers.circuitBreaker("mock-fallback:mock").tryAcquirePermission()).as("the one probe is still to be had").isTrue();
    }

    @Test
    void aRefusalOfToolsIsAProviderErrorHoweverTheAdapterGivesIt() {
        for (boolean thrown : List.of(true, false)) {
            var refusal = new ToolsNotSupportedException("mock-primary");
            var primary = new StreamingAdapter("mock-primary", () -> {
                if (thrown) {
                    throw refusal;
                }
                return Flux.error(refusal);
            });
            var fallback = new StreamingAdapter("mock-fallback", () -> serving("hi"));
            var stream = router(Map.of("mock-primary", primary, "mock-fallback", fallback), CircuitBreakerRegistry.ofDefaults(),
                    BulkheadRegistry.ofDefaults()).stream(streamingRequest());

            Outcome outcome = drain(stream);

            assertThat(outcome.error()).isInstanceOfSatisfying(ProviderStreamException.class, error -> {
                assertThat(error.errorCode()).isEqualTo(ToolsNotSupportedException.ERROR_CODE);
                assertThat(error.httpStatus()).isEqualTo(400);
                assertThat(error).hasMessage(refusal.getMessage());
            });
            assertThat(attributionOf(stream).upstreamAttempts()).isEqualTo(1);
            assertThat(fallback.streamInvocations).as("a refusal does not fail over").hasValue(0);
        }
    }
}
