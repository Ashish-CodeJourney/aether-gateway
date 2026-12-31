package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.router.routing.BuiltLate;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.adapter.JdkFlowAdapter;
import java.util.stream.Stream;
import java.util.function.Supplier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import reactor.core.Disposable;
import com.aether.gateway.core.domain.EndedBy;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** A streamed and a non-streamed call over the same providers tell an observer the same things. */
class AttemptObserverParityTest {

    private enum Kind { SERVES, FAILS, ASKS_TO_WAIT, HAS_NO_CREDENTIALS, REFUSES_THE_REQUEST, NEVER_ANSWERS }

    private static final class Provider implements ProviderAdapter {
        private final String name;
        private final Deque<Kind> next;
        private final Kind then;
        private Set<RequestParameter> ignored = Set.of();

        private Provider(String name, Kind then, Kind... first) {
            this.name = name;
            this.then = then;
            this.next = new ArrayDeque<>(List.of(first));
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            return ignored;
        }

        private Optional<UpstreamFailure> failure(Kind kind) {
            return switch (kind) {
                case SERVES, NEVER_ANSWERS -> Optional.empty();
                case FAILS -> Optional.of(UpstreamFailure.from(new ProviderStreamException(503, "service_unavailable", "down", true)));
                case ASKS_TO_WAIT -> Optional.of(UpstreamFailure.from(
                        new ProviderStreamException(429, "rate_limited", "slow down", true, Optional.of(Duration.ofSeconds(2)))));
                case HAS_NO_CREDENTIALS -> Optional.of(UpstreamFailure.credentialsMissing("no key"));
                case REFUSES_THE_REQUEST -> Optional.of(UpstreamFailure.from(new ProviderStreamException(400, "provider_error", "bad", false)));
            };
        }

        private Kind nextKind() {
            return next.isEmpty() ? then : next.poll();
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return failure(nextKind()).<ProviderResponse>map(UpstreamFailure::asProviderError)
                    .orElseGet(() -> new ProviderResponse.Completion(new ChatCompletionResponse("id", "chat.completion", 1L, request.model(),
                            List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), Usage.of(1, 1))));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            Kind kind = nextKind();
            if (kind == Kind.NEVER_ANSWERS) {
                return JdkFlowAdapter.publisherToFlowPublisher(Flux.never());
            }
            Flux<ProviderResponse.StreamChunk> chunks = failure(kind)
                    .map(failure -> Flux.<ProviderResponse.StreamChunk>error(failure.asStreamException()))
                    .orElseGet(() -> Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", true)));
            return JdkFlowAdapter.publisherToFlowPublisher(chunks);
        }
    }

    private enum Scenario {
        SERVED_FIRST_TRY(List.of(Kind.SERVES), Kind.SERVES),
        FAILED_OVER(List.of(), Kind.FAILS),
        EVERY_PROVIDER_FAILED(List.of(), Kind.FAILS),
        TERMINAL_FAILURE(List.of(), Kind.REFUSES_THE_REQUEST),
        CIRCUIT_OPEN(List.of(), Kind.SERVES),
        EVERY_CIRCUIT_OPEN(List.of(), Kind.SERVES),
        BULKHEAD_FULL(List.of(), Kind.SERVES),
        LAST_BULKHEAD_FULL(List.of(), Kind.FAILS),
        NO_CREDENTIALS(List.of(), Kind.HAS_NO_CREDENTIALS),
        ASKED_AN_EARLIER_REQUEST_TO_WAIT(List.of(Kind.ASKS_TO_WAIT), Kind.SERVES),
        COMES_BACK_AFTER_A_WAIT(List.of(Kind.ASKS_TO_WAIT), Kind.SERVES),
        WOULD_IGNORE_A_PARAMETER(List.of(), Kind.SERVES),
        LAST_WOULD_IGNORE_A_PARAMETER(List.of(), Kind.HAS_NO_CREDENTIALS);

        private final List<Kind> first;
        private final Kind then;

        Scenario(List<Kind> first, Kind then) {
            this.first = first;
            this.then = then;
        }
    }

    private record Run(List<String> events, int upstreamAttempts, List<String> chain) {
    }

    private static final class Recording implements ProviderAttemptObserver {
        private final List<String> events = new CopyOnWriteArrayList<>();

        @Override
        public InFlightAttempt started(ProviderAttempt attempt) {
            String label = attempt.provider() + "#" + attempt.number();
            events.add("start " + label);
            return outcome -> events.add("end " + label + " " + outcome.outcome() + outcome.errorType().map(e -> " " + e).orElse("")
                    + outcome.retryAfter().map(wait -> " after " + Math.round(wait.toMillis() / 1000.0)).orElse(""));
        }
    }

    static Stream<Arguments> scenariosStrictAndNot() {
        return Stream.of(Scenario.values()).flatMap(scenario -> Stream.of(false, true).map(strict -> Arguments.of(scenario, strict)));
    }

    private static ProviderAdapter builtLateAndIgnoringTheSeed(Provider provider) {
        provider.ignored = Set.of(RequestParameter.SEED);
        return BuiltLate.byItsFirstCall(provider);
    }

    private static Run run(Scenario scenario, boolean strict, boolean streamed, ProviderAttemptObserver extra, Recording recording) {
        Provider primary = new Provider("primary", scenario.then, scenario.first.toArray(Kind[]::new));
        Provider fallback = new Provider("fallback", scenario == Scenario.EVERY_PROVIDER_FAILED ? Kind.FAILS : Kind.SERVES);
        ProviderAdapter first = scenario == Scenario.WOULD_IGNORE_A_PARAMETER ? builtLateAndIgnoringTheSeed(primary) : primary;
        ProviderAdapter second = scenario == Scenario.LAST_WOULD_IGNORE_A_PARAMETER ? builtLateAndIgnoringTheSeed(fallback) : fallback;
        RouteConfig route = new RouteConfig("smart",
                List.of(new ChainMember("primary", "m", null), new ChainMember("fallback", "m", null)));
        RoutingSource routing = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.of(route);
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Optional.of(providerName.equals("primary") ? first : second);
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of("smart", route);
            }
        };
        CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        BulkheadRegistry bulkheads = BulkheadRegistry.of(BulkheadConfig.custom()
                .maxConcurrentCalls(1).maxWaitDuration(Duration.ZERO).build());
        switch (scenario) {
            case CIRCUIT_OPEN -> breakers.circuitBreaker("primary:m").transitionToForcedOpenState();
            case EVERY_CIRCUIT_OPEN -> {
                breakers.circuitBreaker("primary:m").transitionToForcedOpenState();
                breakers.circuitBreaker("fallback:m").transitionToForcedOpenState();
            }
            case BULKHEAD_FULL -> bulkheads.bulkhead("primary").tryAcquirePermission();
            case LAST_BULKHEAD_FULL -> bulkheads.bulkhead("fallback").tryAcquirePermission();
            case COMES_BACK_AFTER_A_WAIT -> breakers.circuitBreaker("fallback:m").transitionToForcedOpenState();
            default -> {
            }
        }
        ResilientRouter router = new ResilientRouter(routing, breakers, bulkheads, new RetryRules(new RetryBackoff(0, 0), 1),
                Duration.ofMinutes(5), null, new SimulatedTime() {
            private long nanos;

            @Override
            public long getAsLong() {
                return nanos;
            }

            @Override
            public void pass(Duration duration) {
                nanos += duration.toNanos();
            }
        });
        ChatCompletionRequest plain = new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "hi")), streamed);
        ChatCompletionRequest request = strict ? plain.withOptions(GenerationOptions.NONE.withSeed(7L).withStrict(true)) : plain;
        if (scenario == Scenario.ASKED_AN_EARLIER_REQUEST_TO_WAIT) {
            router.complete(request);
        }
        ProviderAttemptObserver observer = extra == ProviderAttemptObserver.NOOP ? recording : attempt -> {
            recording.started(attempt);
            return extra.started(attempt);
        };
        if (!streamed) {
            return switch (router.complete(request, observer)) {
                case ProviderResponse.Completion served ->
                        new Run(recording.events, served.upstreamAttempts(), served.failoverChain());
                case ProviderResponse.ProviderError failed ->
                        new Run(recording.events, failed.upstreamAttempts(), failed.failoverChain());
                case ProviderResponse.StreamChunk chunk -> throw new AssertionError(chunk);
            };
        }
        Flow.Publisher<ProviderResponse.StreamChunk> stream = router.stream(request, observer);
        JdkFlowAdapter.flowPublisherToFlux(stream).onErrorResume(failure -> Flux.empty()).collectList().block(Duration.ofSeconds(5));
        StreamAttribution attribution = ((AttributedStream) stream).attribution().orElseThrow();
        return new Run(recording.events, attribution.upstreamAttempts(), attribution.failoverChain());
    }

    @ParameterizedTest
    @MethodSource("scenariosStrictAndNot")
    void aStreamReportsTheSameAttemptsAsACallThatIsNotStreamed(Scenario scenario, boolean strict) {
        Run plain = run(scenario, strict, false, ProviderAttemptObserver.NOOP, new Recording());
        Run streamed = run(scenario, strict, true, ProviderAttemptObserver.NOOP, new Recording());

        assertThat(streamed.events()).containsExactlyElementsOf(plain.events());
        assertThat(streamed.upstreamAttempts()).isEqualTo(plain.upstreamAttempts());
        assertThat(streamed.chain()).isEqualTo(plain.chain());
    }

    @ParameterizedTest
    @MethodSource("scenariosStrictAndNot")
    void anObserverThatThrowsChangesNothingAboutAStream(Scenario scenario, boolean strict) {
        Run quiet = run(scenario, strict, true, ProviderAttemptObserver.NOOP, new Recording());
        Run throwing = run(scenario, strict, true, attempt -> {
            throw new IllegalStateException("observer");
        }, new Recording());

        assertThat(throwing.upstreamAttempts()).isEqualTo(quiet.upstreamAttempts());
        assertThat(throwing.chain()).isEqualTo(quiet.chain());
    }

    @Test
    void aStreamGivenUpOnBeforeItsFirstChunkStillSaysWhichProvidersWereCalled() {
        Provider silent = new Provider("primary", Kind.NEVER_ANSWERS);
        RouteConfig route = new RouteConfig("smart", List.of(new ChainMember("primary", "m", null)));
        RoutingSource routing = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.of(route);
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Optional.of(silent);
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of("smart", route);
            }
        };
        Recording recording = new Recording();
        ResilientRouter router = new ResilientRouter(routing, CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(),
                new RetryBackoff(0, 0), 1, Duration.ofSeconds(30), null);
        Flow.Publisher<ProviderResponse.StreamChunk> stream = router.stream(
                new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "hi")), true), recording);

        JdkFlowAdapter.flowPublisherToFlux(stream).subscribe().dispose();

        assertThat(((AttributedStream) stream).attribution()).hasValueSatisfying(attribution -> {
            assertThat(attribution.upstreamAttempts()).isEqualTo(1);
            assertThat(attribution.failoverChain()).containsExactly("primary");
            assertThat(attribution.servedByProvider()).isNull();
            assertThat(attribution.endedBy()).contains(new EndedBy("primary", "m"));
        });
        assertThat(recording.events).containsExactly("start primary#1", "end primary#1 failed cancelled");
    }

    /**
     * The failover runs on another thread, and the reader gives up while the
     * fallback's adapter is still being called: nothing has failed or
     * answered there yet.
     */
    @Test
    void aStreamGivenUpOnDuringAFailoverNamesTheProviderBeingCalled() throws InterruptedException {
        CountDownLatch callingTheFallback = new CountDownLatch(1);
        CountDownLatch givenUp = new CountDownLatch(1);
        ProviderAdapter primary = streaming("primary", () -> Flux.<ProviderResponse.StreamChunk>error(
                new ProviderStreamException(429, "rate_limited", "slow down", true, Optional.of(Duration.ofSeconds(2))))
                .delaySubscription(Duration.ofMillis(10)));
        ProviderAdapter fallback = streaming("fallback", () -> {
            callingTheFallback.countDown();
            try {
                givenUp.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Flux.never();
        });
        ResilientRouter router = new ResilientRouter(routing(primary, fallback), CircuitBreakerRegistry.ofDefaults(),
                BulkheadRegistry.ofDefaults(), new RetryBackoff(0, 0), 1, Duration.ofSeconds(30), null);
        Flow.Publisher<ProviderResponse.StreamChunk> stream = router.stream(
                new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "hi")), true));

        Disposable reading = JdkFlowAdapter.flowPublisherToFlux(stream).subscribe();
        assertThat(callingTheFallback.await(5, TimeUnit.SECONDS)).isTrue();
        reading.dispose();
        givenUp.countDown();

        assertThat(((AttributedStream) stream).attribution()).hasValueSatisfying(attribution -> {
            assertThat(attribution.upstreamAttempts()).isEqualTo(2);
            assertThat(attribution.failoverChain()).containsExactly("primary", "fallback");
            assertThat(attribution.endedBy()).contains(new EndedBy("fallback", "m"));
        });
    }

    // ---- an adapter that throws instead of returning a stream ----

    private enum Thrown {
        IS_DOWN(new ProviderStreamException(503, "service_unavailable", "down", true)),
        REFUSES_THE_REQUEST(new ProviderStreamException(400, "provider_error", "bad", false)),
        REFUSES_THE_CREDENTIALS(UpstreamFailure.credentialsRefused(401).asStreamException()),
        FORBIDS_THE_CALL(UpstreamFailure.credentialsRefused(403).asStreamException()),
        HAS_NO_CREDENTIALS(UpstreamFailure.credentialsMissing("no key").asStreamException()),
        HAS_A_BUG(new IllegalStateException("bug")),
        LACKS_A_CLASS(new NoClassDefFoundError("missing")),
        THROWS_A_CHECKED_EXCEPTION(new IOException("reset"));

        private final Throwable failure;

        Thrown(Throwable failure) {
            this.failure = failure;
        }
    }

    /** Throws the failure of a stream; a call that is not streamed reports the same one as its answer where it can. */
    private static ProviderAdapter throwing(String name, Throwable failure) {
        return new ProviderAdapter() {
            @Override
            public String providerName() {
                return name;
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                if (failure instanceof ProviderStreamException reported) {
                    return UpstreamFailure.from(reported).asProviderError();
                }
                throw AttemptObserverParityTest.<RuntimeException>undeclared(failure);
            }

            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                throw AttemptObserverParityTest.<RuntimeException>undeclared(failure);
            }
        };
    }

    /** Throws it as Kotlin or {@code @SneakyThrows} would: a checked exception too, which no signature declares. */
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T undeclared(Throwable failure) throws T {
        throw (T) failure;
    }

    private record Counted(List<String> events, String ending, List<String> breakers, List<Integer> freeSlots) {
    }

    private static Counted count(ProviderAdapter primary, ProviderAdapter fallback, boolean streamed) {
        CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        BulkheadRegistry bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).maxWaitDuration(Duration.ZERO).build());
        ResilientRouter router = new ResilientRouter(routing(primary, fallback), breakers, bulkheads, new RetryBackoff(0, 0), 1,
                Duration.ofMinutes(5), null);
        ChatCompletionRequest request = new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "hi")), streamed);
        Recording recording = new Recording();
        String ending = streamed ? endOfTheStream(router, request, recording) : endOfTheCall(router, request, recording);
        List<String> names = List.of("primary", "fallback");
        return new Counted(List.copyOf(recording.events), ending,
                names.stream().map(name -> breakers.circuitBreaker(name + ":m").getMetrics())
                        .map(counted -> counted.getNumberOfFailedCalls() + " failed, " + counted.getNumberOfSuccessfulCalls() + " fine").toList(),
                names.stream().map(name -> bulkheads.bulkhead(name).getMetrics().getAvailableConcurrentCalls()).toList());
    }

    private static String endOfTheCall(ResilientRouter router, ChatCompletionRequest request, ProviderAttemptObserver observer) {
        try {
            return switch (router.complete(request, observer)) {
                case ProviderResponse.Completion served -> "served " + served.failoverChain() + " " + served.upstreamAttempts();
                case ProviderResponse.ProviderError failed ->
                        failed.httpStatus() + " " + failed.errorCode() + " " + failed.failoverChain() + " " + failed.upstreamAttempts();
                case ProviderResponse.StreamChunk chunk -> throw new AssertionError(chunk);
            };
        } catch (IllegalStateException | LinkageError thrown) {
            return thrown.toString();
        }
    }

    private static String endOfTheStream(ResilientRouter router, ChatCompletionRequest request, ProviderAttemptObserver observer) {
        Flow.Publisher<ProviderResponse.StreamChunk> stream = router.stream(request, observer);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        JdkFlowAdapter.flowPublisherToFlux(stream).onErrorResume(ended -> {
            failure.set(ended);
            return Flux.empty();
        }).collectList().block(Duration.ofSeconds(5));
        StreamAttribution attribution = ((AttributedStream) stream).attribution().orElseThrow();
        String calls = " " + attribution.failoverChain() + " " + attribution.upstreamAttempts();
        return switch (failure.get()) {
            case null -> "served" + calls;
            case ProviderStreamException failed -> failed.httpStatus() + " " + failed.errorCode() + calls;
            case Throwable thrown -> thrown.toString();
        };
    }

    @ParameterizedTest
    @EnumSource(Thrown.class)
    void aStreamThatItsFirstProviderFailsByThrowingIsCountedLikeACallThatIsNotStreamed(Thrown thrown) {
        ProviderAdapter primary = throwing("primary", thrown.failure);
        ProviderAdapter fallback = new Provider("fallback", Kind.SERVES);

        assertThat(count(primary, fallback, true)).isEqualTo(count(primary, fallback, false));
    }

    @ParameterizedTest
    @EnumSource(Thrown.class)
    void aStreamThatItsLastProviderFailsByThrowingIsCountedLikeACallThatIsNotStreamed(Thrown thrown) {
        ProviderAdapter primary = new Provider("primary", Kind.FAILS);
        ProviderAdapter fallback = throwing("fallback", thrown.failure);

        assertThat(count(primary, fallback, true)).isEqualTo(count(primary, fallback, false));
    }

    private static ProviderAdapter streaming(String name, Supplier<Flux<ProviderResponse.StreamChunk>> answer) {
        return new ProviderAdapter() {
            @Override
            public String providerName() {
                return name;
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                throw new UnsupportedOperationException("not under test");
            }

            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                return JdkFlowAdapter.publisherToFlowPublisher(answer.get());
            }
        };
    }

    private static RoutingSource routing(ProviderAdapter... providers) {
        RouteConfig route = new RouteConfig("smart",
                Stream.of(providers).map(provider -> new ChainMember(provider.providerName(), "m", null)).toList());
        return new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.of(route);
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Stream.of(providers).filter(provider -> provider.providerName().equals(providerName)).findFirst();
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of("smart", route);
            }
        };
    }
}
