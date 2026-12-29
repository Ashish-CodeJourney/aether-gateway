package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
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
import com.aether.gateway.router.resilience.CredentialWatch;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.resilience.RetryRules;
import com.aether.gateway.router.resilience.SimulatedTime;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A provider that could not be built at load is built by the first
 * request that calls it. That request is told exactly what the next one
 * is, wherever in its chain the provider is and whatever became of the
 * others.
 */
class RequestThatBuildsAProviderTest {

    private static final int CHAINS = 6_000;
    private static final long SEED = 42;

    private enum Kind {
        SERVES(null),
        HAS_NO_CREDENTIALS(UpstreamFailure.credentialsMissing("no key")),
        IS_DOWN(UpstreamFailure.httpStatus(503, "down")),
        IS_RATE_LIMITED(UpstreamFailure.httpStatus(429, "slow down")),
        ASKS_FOR_A_SHORT_WAIT(UpstreamFailure.httpStatus(429, "slow down").withRetryAfter(Optional.of(Duration.ofSeconds(2)))),
        ASKS_FOR_A_LONG_WAIT(UpstreamFailure.httpStatus(429, "slow down").withRetryAfter(Optional.of(Duration.ofSeconds(50)))),
        REFUSES_THE_REQUEST(UpstreamFailure.httpStatus(400, "bad")),
        REFUSES_THE_KEY(UpstreamFailure.httpStatus(401, "key"));

        private final UpstreamFailure failure;

        Kind(UpstreamFailure failure) {
            this.failure = failure;
        }
    }

    private enum Door { OPEN, CIRCUIT_OPEN, BULKHEAD_FULL }

    /** {@code first} are its answers to the first calls, {@code then} to all others. */
    private record Member(String name, Door door, List<Kind> first, Kind then, boolean ignoresTheParameter) {
    }

    private record Chain(List<Member> members, String builtLate, boolean streamed, boolean strict, int retries) {
    }

    private static final class Provider implements ProviderAdapter {
        private final Member member;
        private final Deque<Kind> next;

        private Provider(Member member) {
            this.member = member;
            this.next = new ArrayDeque<>(member.first());
        }

        private Optional<UpstreamFailure> failure() {
            return Optional.ofNullable((next.isEmpty() ? member.then() : next.poll()).failure);
        }

        @Override
        public String providerName() {
            return member.name();
        }

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            return member.ignoresTheParameter() ? Set.of(RequestParameter.SEED) : Set.of();
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return failure().<ProviderResponse>map(UpstreamFailure::asProviderError).orElseGet(() -> new ProviderResponse.Completion(
                    new ChatCompletionResponse("id", "chat.completion", 1L, request.model(),
                            List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), Usage.of(1, 1))));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.defer(() -> failure()
                    .map(failure -> Flux.<ProviderResponse.StreamChunk>error(failure.asStreamException()))
                    .orElseGet(() -> Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", true)))));
        }
    }

    private static final class Time implements SimulatedTime {
        private long nanos;

        @Override
        public long getAsLong() {
            return nanos;
        }

        @Override
        public void pass(Duration duration) {
            nanos += duration.toNanos();
        }
    }

    /** Everything a caller, the operator and an observer can tell two requests apart by. */
    private record Told(String answer, List<String> chain, int upstreamAttempts, Set<RequestParameter> ignored, String endedBy, int attemptCount,
                        List<String> events, List<String> breakersAndBulkheads) {
    }

    /** The try that found out what the provider ignores is reported to observers and is the one thing the next request does not have. */
    private static ProviderAttemptObserver into(List<String> events) {
        return attempt -> outcome -> {
            if (!outcome.errorType().equals(Optional.of(AttemptOutcome.WOULD_IGNORE_PARAMETER))) {
                events.add(attempt.provider() + " " + outcome.outcome() + " " + outcome.errorType().orElse("") + " "
                        + outcome.retryAfter().map(Duration::toString).orElse(""));
            }
        };
    }

    private static RoutingSource routing(Map<String, ProviderAdapter> adapters, List<String> chain) {
        RouteConfig route = new RouteConfig("smart", chain.stream().map(name -> new ChainMember(name, "m", null)).toList());
        return new CredentialWatch(new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.of(route);
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Optional.ofNullable(adapters.get(providerName));
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of("smart", route);
            }
        }, refusal -> { });
    }

    private static ChatCompletionRequest request(boolean streamed, boolean strict) {
        return new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "hi")), streamed)
                .withOptions(GenerationOptions.NONE.withSeed(7L).withStrict(strict));
    }

    private static Told send(Chain chain, boolean builtAlready) {
        Map<String, ProviderAdapter> adapters = chain.members().stream().map(Provider::new).collect(Collectors.toMap(Provider::providerName,
                provider -> builtAlready || !provider.providerName().equals(chain.builtLate()) ? provider : BuiltLate.byItsFirstCall(provider)));
        CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        BulkheadRegistry bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).maxWaitDuration(Duration.ZERO).build());
        chain.members().forEach(member -> {
            switch (member.door()) {
                case OPEN -> { }
                case CIRCUIT_OPEN -> breakers.circuitBreaker(member.name() + ":m").transitionToForcedOpenState();
                case BULKHEAD_FULL -> bulkheads.bulkhead(member.name()).tryAcquirePermission();
            }
        });
        ResilientRouter router = new ResilientRouter(routing(adapters, chain.members().stream().map(Member::name).toList()), breakers, bulkheads,
                new RetryRules(new RetryBackoff(0, 0), chain.retries()), Duration.ofMinutes(5), null, new Time());
        List<String> events = new ArrayList<>();
        Told told = chain.streamed() ? streamed(router, chain, events) : notStreamed(router, chain, events);
        return new Told(told.answer(), told.chain(), told.upstreamAttempts(), told.ignored(), told.endedBy(), told.attemptCount(), events,
                chain.members().stream().map(member -> {
                    CircuitBreaker breaker = breakers.circuitBreaker(member.name() + ":m");
                    return member.name() + " " + breaker.getState() + " " + breaker.getMetrics().getNumberOfFailedCalls() + " failed "
                            + breaker.getMetrics().getNumberOfSuccessfulCalls() + " succeeded "
                            + bulkheads.bulkhead(member.name()).getMetrics().getAvailableConcurrentCalls() + " free";
                }).toList());
    }

    private static Told notStreamed(ResilientRouter router, Chain chain, List<String> events) {
        return switch (router.complete(request(false, chain.strict()), into(events))) {
            case ProviderResponse.Completion served -> new Told("200 " + served.servedByProvider() + " " + served.servedModel(),
                    served.failoverChain(), served.upstreamAttempts(), served.ignoredParameters(), "", served.attemptCount(), List.of(), List.of());
            case ProviderResponse.ProviderError failed -> new Told(
                    failed.httpStatus() + " " + failed.errorCode() + " " + failed.message() + " " + failed.retryable() + " " + failed.retryAfter(),
                    failed.failoverChain(), failed.upstreamAttempts(), Set.of(), failed.endedBy().toString(), failed.attemptCount(), List.of(), List.of());
            case ProviderResponse.StreamChunk chunk -> throw new AssertionError(chunk);
        };
    }

    private static Told streamed(ResilientRouter router, Chain chain, List<String> events) {
        Flow.Publisher<ProviderResponse.StreamChunk> stream = router.stream(request(true, chain.strict()), into(events));
        String answer = JdkFlowAdapter.flowPublisherToFlux(stream).map(ProviderResponse.StreamChunk::deltaContent).collect(Collectors.joining())
                .onErrorResume(ProviderStreamException.class, failed -> Mono.just(failed.httpStatus() + " "
                        + failed.errorCode() + " " + failed.getMessage() + " " + failed.retryable() + " " + failed.retryAfter()))
                .block(Duration.ofSeconds(20));
        StreamAttribution attribution = AttributedStream.attributionOf(stream).orElseThrow();
        return new Told(answer + " " + attribution.servedByProvider() + " " + attribution.servedModel(), attribution.failoverChain(),
                attribution.upstreamAttempts(), attribution.ignoredParameters(), attribution.endedBy().toString(), attribution.attemptCount(),
                List.of(), List.of());
    }

    private static <T> T oneOf(Random random, T[] values) {
        return values[random.nextInt(values.length)];
    }

    private static Chain randomChain(Random random) {
        int builtLate = random.nextInt(3);
        List<Member> members = IntStream.range(0, 3).mapToObj(index -> new Member("p" + index,
                // one that is turned away at the door is not built by this request
                index != builtLate && random.nextInt(4) == 0 ? oneOf(random, Door.values()) : Door.OPEN,
                IntStream.range(0, random.nextInt(3)).mapToObj(call -> oneOf(random, Kind.values())).toList(),
                oneOf(random, Kind.values()),
                index == builtLate)).toList();
        return new Chain(members, "p" + builtLate, random.nextBoolean(), random.nextInt(4) > 0, random.nextInt(3));
    }

    @Test
    void isToldWhatTheNextOneIsOnAnyChain() {
        Random random = new Random(SEED);

        List<String> differences = Stream.generate(() -> randomChain(random)).limit(CHAINS).flatMap(chain -> {
            Told next = send(chain, true);
            Told building = send(chain, false);
            return building.equals(next) ? Stream.empty() : Stream.of(chain + "\n  building " + building + "\n  next     " + next);
        }).toList();

        assertThat(differences.stream().limit(3)).as("%d of %d chains differ, the first of them", differences.size(), CHAINS).isEmpty();
    }

    private static Member noCredentials(String name) {
        return new Member(name, Door.OPEN, List.of(), Kind.HAS_NO_CREDENTIALS, false);
    }

    private static Member lateAndIgnoring(String name) {
        return new Member(name, Door.OPEN, List.of(), Kind.SERVES, true);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void isToldThatCredentialsAreMissingWhenTheProviderItBuiltIsNotOneItMayBeSentTo(boolean streamed) {
        Told told = send(new Chain(List.of(noCredentials("p0"), lateAndIgnoring("p1")), "p1", streamed, true, 1), false);

        assertThat(told.answer()).startsWith("401 provider_credentials_missing no key");
        assertThat(told.chain()).containsExactly("p0");
        assertThat(told.upstreamAttempts()).isZero();
        assertThat(told.events()).containsExactly("p0 failed provider_credentials_missing ");
    }

    /** Two models of one provider: the first call to it settles what both ignore. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void isToldSoAlsoWhenTheProviderIsInTheChainTwice(boolean streamed) {
        Member missing = noCredentials("p0");
        Member late = lateAndIgnoring("p1");
        Map<String, ProviderAdapter> adapters = Map.of("p0", new Provider(missing), "p1", BuiltLate.byItsFirstCall(new Provider(late)));
        ResilientRouter router = new ResilientRouter(routing(adapters, List.of("p0", "p1", "p1")), CircuitBreakerRegistry.ofDefaults(),
                BulkheadRegistry.ofDefaults(), new RetryRules(new RetryBackoff(0, 0), 0), Duration.ofMinutes(5), null, new Time());
        List<String> events = new ArrayList<>();
        Chain chain = new Chain(List.of(missing, late, late), "p1", streamed, true, 0);

        Told told = streamed ? streamed(router, chain, events) : notStreamed(router, chain, events);

        assertThat(told.answer()).startsWith("401 provider_credentials_missing");
        assertThat(events).containsExactly("p0 failed provider_credentials_missing ");
    }

    /** What became of the first provider is known once the one built for the request answers, not when its stream is over. */
    @Test
    void anObserverLearnsThatTheRequestMovedOnWithTheFirstChunkOfTheProviderBuiltForIt() throws InterruptedException {
        ProviderAdapter silentAfterOneChunk = streaming("p1", Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", false))
                .concatWith(Flux.never()));
        List<String> events = new CopyOnWriteArrayList<>();

        CountDownLatch firstChunk = new CountDownLatch(1);
        Disposable reading = readWithAFirstProviderThatIsDown(silentAfterOneChunk, events, firstChunk);

        assertThat(firstChunk.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(events).containsExactly("p0 failed_over provider_error ");
        reading.dispose();
        assertThat(events).containsExactly("p0 failed_over provider_error ", "p1 served  ");
    }

    @Test
    void anObserverIsToldHowEveryAttemptEndedWhenTheReaderGivesUp() {
        List<String> events = new CopyOnWriteArrayList<>();

        readWithAFirstProviderThatIsDown(streaming("p1", Flux.never()), events, new CountDownLatch(1)).dispose();

        assertThat(events).containsExactlyInAnyOrder("p0 failed_over provider_error ", "p1 failed cancelled ");
    }

    private static Disposable readWithAFirstProviderThatIsDown(ProviderAdapter late, List<String> events, CountDownLatch read) {
        Provider down = new Provider(new Member("p0", Door.OPEN, List.of(), Kind.IS_DOWN, false));
        ResilientRouter router = new ResilientRouter(routing(Map.of("p0", down, "p1", BuiltLate.byItsFirstCall(late)), List.of("p0", "p1")),
                CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(), new RetryRules(new RetryBackoff(0, 0), 0),
                Duration.ofMinutes(5), null, new Time());
        return JdkFlowAdapter.flowPublisherToFlux(router.stream(request(true, true), into(events))).subscribe(chunk -> read.countDown());
    }

    private static ProviderAdapter streaming(String name, Flux<ProviderResponse.StreamChunk> chunks) {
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
                return JdkFlowAdapter.publisherToFlowPublisher(chunks);
            }
        };
    }
}
