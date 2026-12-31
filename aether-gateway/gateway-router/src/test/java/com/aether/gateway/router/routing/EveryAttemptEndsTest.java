package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.router.resilience.BreakerHintGateway;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.resilience.RetryRules;
import com.aether.gateway.router.resilience.SimulatedTime;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An observer that was told an attempt started is told once how it ended,
 * also when the router first has to find out whether another provider
 * follows, and whatever goes wrong meanwhile.
 */
class EveryAttemptEndsTest {

    private static final UpstreamFailure DOWN = UpstreamFailure.httpStatus(503, "down");
    private static final Set<RequestParameter> IGNORES_THE_SEED = Set.of(RequestParameter.SEED);
    private static final int CHAINS = 8_000;

    private static final BreakerHintGateway NO_HINTS = new BreakerHintGateway() {
        @Override
        public void publishOpen(String provider, String model) {
        }

        @Override
        public boolean isHintedOpen(String provider, String model) {
            return false;
        }
    };

    private record Provider(String providerName, Set<RequestParameter> ignores, Optional<UpstreamFailure> failure) implements ProviderAdapter {

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            return ignores;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return failure.orElse(DOWN).asProviderError();
        }

        @Override
        public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(failure
                    .map(failed -> Flux.<StreamChunk>error(failed.asStreamException()))
                    .orElseGet(() -> Flux.just(new StreamChunk("s", 0, "hi", true))));
        }
    }

    private static ProviderAdapter down(String name) {
        return new Provider(name, Set.of(), Optional.of(DOWN));
    }

    private static ProviderAdapter ignoring(String name) {
        return new Provider(name, IGNORES_THE_SEED, Optional.of(DOWN));
    }

    private static ProviderAdapter late(String name, Supplier<ProviderAdapter> build) {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        return late(name, build, now);
    }

    private static ProviderAdapter late(String name, Supplier<ProviderAdapter> build, AtomicReference<Instant> now) {
        ProviderAdapter late = new DeferredProviderAdapter(name, build, now::get, warning -> { }, "not resolved");
        now.set(now.get().plus(Duration.ofHours(1)));
        return late;
    }

    private record Observed(List<String> events, String answer) {

        void hasOneEndForEveryStart() {
            assertThat(countsOf("start ")).as("%s %s", events, answer).isEqualTo(countsOf("end "));
            assertThat(countsOf("start ").values()).allMatch(count -> count == 1);
        }

        private Map<String, Integer> countsOf(String kind) {
            Map<String, Integer> counts = new HashMap<>();
            events.stream().filter(event -> event.startsWith(kind)).map(event -> event.split(" ")[1]).forEach(attempt -> counts.merge(attempt, 1, Integer::sum));
            return counts;
        }
    }

    private static ProviderAttemptObserver into(List<String> events) {
        return attempt -> {
            String label = attempt.provider() + "#" + attempt.number();
            events.add("start " + label);
            return outcome -> events.add("end " + label + " " + outcome.outcome() + " " + outcome.errorType().orElse(""));
        };
    }

    private static class Routing implements RoutingSource {
        private final Map<String, ProviderAdapter> adapters;
        private final RouteConfig route;

        private Routing(ProviderAdapter... chain) {
            this.adapters = new HashMap<>();
            List.of(chain).forEach(adapter -> adapters.put(adapter.providerName(), adapter));
            this.route = new RouteConfig("smart", List.of(chain).stream().map(adapter -> new ChainMember(adapter.providerName(), "m", null)).toList());
        }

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
    }

    private static CircuitBreakerRegistry opensAtTheFirstFailure() {
        return CircuitBreakerRegistry.of(CircuitBreakerConfig.custom().minimumNumberOfCalls(1).slidingWindowSize(5).build());
    }

    private static BulkheadRegistry oneSlotEach() {
        return BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).maxWaitDuration(Duration.ZERO).build());
    }

    private static ResilientRouter router(RoutingSource routing, CircuitBreakerRegistry breakers, BulkheadRegistry bulkheads, BreakerHintGateway hints) {
        return new ResilientRouter(routing, breakers, bulkheads, new RetryBackoff(0, 0), 0, UpstreamTimeouts.DEFAULTS, hints);
    }

    private static ChatCompletionRequest strict(boolean streamed) {
        return new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "hi")), streamed)
                .withOptions(GenerationOptions.NONE.withSeed(7L).withStrict(true));
    }

    private static Observed send(ResilientRouter router, boolean streamed) {
        List<String> events = new CopyOnWriteArrayList<>();
        String answer;
        try {
            answer = streamed
                    ? "" + JdkFlowAdapter.flowPublisherToFlux(router.stream(strict(true), into(events))).collectList().block(Duration.ofSeconds(5))
                    : router.complete(strict(false), into(events)).toString();
        } catch (ProviderStreamException failed) {
            answer = failed.httpStatus() + " " + failed.errorCode();
        } catch (RuntimeException | Error thrown) {
            answer = "thrown " + thrown;
        }
        return new Observed(events, answer);
    }

    private static void callFromAnotherRequest(ProviderAdapter provider) {
        try {
            provider.invoke(strict(false));
        } catch (RuntimeException notEligible) {
            // it is built now, which is what the call was for
        }
    }

    // ---- another request builds the provider that was turned away ----

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whenTheProviderHadNoFreeSlotAndIsBuiltByAnotherRequestMeanwhile(boolean streamed) {
        ProviderAdapter first = late("p0", () -> ignoring("p0"));
        ProviderAdapter second = late("p1", () -> {
            callFromAnotherRequest(first);
            return ignoring("p1");
        });
        BulkheadRegistry bulkheads = oneSlotEach();
        bulkheads.bulkhead("p0").tryAcquirePermission();

        Observed observed = send(router(new Routing(first, second), CircuitBreakerRegistry.ofDefaults(), bulkheads, NO_HINTS), streamed);

        assertThat(observed.answer()).contains("unsupported_parameter");
        observed.hasOneEndForEveryStart();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whenTheBuildFailedAndAnotherRequestBuildsTheProviderMeanwhile(boolean streamed) {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        AtomicInteger builds = new AtomicInteger();
        ProviderAdapter first = late("p0", () -> {
            if (builds.incrementAndGet() == 1) {
                throw new IllegalStateException("token host");
            }
            return ignoring("p0");
        }, now);
        ProviderAdapter second = late("p1", () -> {
            now.set(now.get().plus(Duration.ofHours(1)));
            callFromAnotherRequest(first);
            return ignoring("p1");
        });

        Observed observed = send(router(new Routing(first, second), CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(), NO_HINTS), streamed);

        assertThat(observed.answer()).contains("unsupported_parameter");
        observed.hasOneEndForEveryStart();
    }

    // ---- something else fails ----

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whenTheHintForTheNextProviderCannotBeRead(boolean streamed) {
        BreakerHintGateway hints = new BreakerHintGateway() {
            @Override
            public void publishOpen(String provider, String model) {
            }

            @Override
            public boolean isHintedOpen(String provider, String model) {
                if (provider.equals("p1")) {
                    throw new IllegalStateException("redis");
                }
                return false;
            }
        };

        Observed observed = send(router(new Routing(down("p0"), late("p1", () -> down("p1"))), CircuitBreakerRegistry.ofDefaults(),
                BulkheadRegistry.ofDefaults(), hints), streamed);

        assertThat(observed.answer()).contains("redis");
        assertThat(observed.events()).containsExactly("start p0#1", "end p0#1 failed_over provider_error");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whenAnOpenCircuitCannotBePublished(boolean streamed) {
        BreakerHintGateway hints = new BreakerHintGateway() {
            @Override
            public void publishOpen(String provider, String model) {
                throw new IllegalStateException("redis");
            }

            @Override
            public boolean isHintedOpen(String provider, String model) {
                return false;
            }
        };

        Observed observed = send(router(new Routing(down("p0"), late("p1", () -> down("p1"))), opensAtTheFirstFailure(),
                BulkheadRegistry.ofDefaults(), hints), streamed);

        assertThat(observed.answer()).contains("redis");
        assertThat(observed.events()).containsExactly("start p0#1", "end p0#1 failed_over provider_error");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whenTheNextProviderCannotBeLookedUp(boolean streamed) {
        Routing routing = new Routing(down("p0"), late("p1", () -> down("p1"))) {
            private final AtomicInteger lookups = new AtomicInteger();

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                if (providerName.equals("p1") && lookups.incrementAndGet() > 1) {
                    throw new IllegalStateException("routing");
                }
                return super.adapterFor(providerName);
            }
        };

        Observed observed = send(router(routing, CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(), NO_HINTS), streamed);

        assertThat(observed.answer()).contains("routing");
        assertThat(observed.events()).containsExactly("start p0#1", "end p0#1 failed_over provider_error");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whenAClassOfTheNextProviderIsMissing(boolean streamed) {
        CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        BulkheadRegistry bulkheads = oneSlotEach();

        Observed observed = send(router(new Routing(down("p0"), late("p1", () -> {
            throw new NoClassDefFoundError("sdk");
        })), breakers, bulkheads, NO_HINTS), streamed);

        assertThat(observed.answer()).as("a build that failed, as any other").contains("no_healthy_provider");
        observed.hasOneEndForEveryStart();
        assertThat(bulkheads.bulkhead("p1").getMetrics().getAvailableConcurrentCalls()).isEqualTo(1);
        assertThat(breakers.circuitBreaker("p1:m").getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
    }

    // ---- when the end is told ----

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void beforeTheEndOfTheAttemptThatFollowed(boolean streamed) {
        ProviderAdapter third = late("p2", () -> down("p2"));

        Observed observed = send(router(new Routing(down("p0"), late("p1", () -> new Provider("p1", Set.of(), Optional.of(
                UpstreamFailure.httpStatus(400, "bad")))), third), CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(), NO_HINTS), streamed);

        assertThat(observed.events()).containsExactly("start p0#1", "start p1#2", "end p0#1 failed_over provider_error", "end p1#2 failed provider_error");
    }

    /** The first provider fails in no time, the one built for the request takes one and a half seconds. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void withTheTimeThatHasPassedSinceItReallyEnded(boolean streamed) {
        AtomicLong nanos = new AtomicLong();
        SimulatedTime time = new SimulatedTime() {
            @Override
            public long getAsLong() {
                return nanos.get();
            }

            @Override
            public void pass(Duration duration) {
                nanos.addAndGet(duration.toNanos());
            }
        };
        ProviderAdapter slow = new ProviderAdapter() {
            @Override
            public String providerName() {
                return "p1";
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                time.pass(Duration.ofMillis(1500));
                return DOWN.asProviderError();
            }

            @Override
            public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                time.pass(Duration.ofMillis(1500));
                return JdkFlowAdapter.publisherToFlowPublisher(Flux.just(new StreamChunk("s", 0, "hi", true)));
            }
        };
        ResilientRouter router = new ResilientRouter(new Routing(down("p0"), late("p1", () -> slow)), CircuitBreakerRegistry.ofDefaults(),
                BulkheadRegistry.ofDefaults(), new RetryRules(new RetryBackoff(0, 0), 0), Duration.ofMinutes(5), NO_HINTS, time);
        Map<String, Duration> lasted = new ConcurrentHashMap<>();
        ProviderAttemptObserver measuring = attempt -> {
            long started = nanos.get();
            return new ProviderAttemptObserver.InFlightAttempt() {
                @Override
                public void ended(AttemptOutcome outcome) {
                    endedEarlier(outcome, Duration.ZERO);
                }

                @Override
                public void endedEarlier(AttemptOutcome outcome, Duration ago) {
                    lasted.put(attempt.provider(), Duration.ofNanos(nanos.get() - started).minus(ago));
                }
            };
        };

        if (streamed) {
            JdkFlowAdapter.flowPublisherToFlux(router.stream(strict(true), measuring)).blockLast(Duration.ofSeconds(5));
        } else {
            router.complete(strict(false), measuring);
        }

        assertThat(lasted).isEqualTo(Map.of("p0", Duration.ZERO, "p1", Duration.ofMillis(1500)));
    }

    /** The failover runs on another thread, and nothing of the next provider's has started that a cancellation could end. */
    @Test
    void atOnceWhenTheReaderGivesUpWhileTheNextProviderIsBeingLookedInto() throws InterruptedException {
        CountDownLatch askingForTheHint = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        BreakerHintGateway slow = new BreakerHintGateway() {
            @Override
            public void publishOpen(String provider, String model) {
            }

            @Override
            public boolean isHintedOpen(String provider, String model) {
                if (provider.equals("p1")) {
                    askingForTheHint.countDown();
                    try {
                        goOn.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return false;
            }
        };
        ProviderAdapter failsLater = new ProviderAdapter() {
            @Override
            public String providerName() {
                return "p0";
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                throw new UnsupportedOperationException("not under test");
            }

            @Override
            public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                return JdkFlowAdapter.publisherToFlowPublisher(Flux.<StreamChunk>error(DOWN.asStreamException()).delaySubscription(Duration.ofMillis(10)));
            }
        };
        List<String> events = new CopyOnWriteArrayList<>();
        ResilientRouter router = router(new Routing(failsLater, late("p1", () -> down("p1"))), CircuitBreakerRegistry.ofDefaults(),
                BulkheadRegistry.ofDefaults(), slow);
        try {
            Disposable reading = JdkFlowAdapter.flowPublisherToFlux(router.stream(strict(true), into(events))).subscribe();
            assertThat(askingForTheHint.await(10, TimeUnit.SECONDS)).isTrue();

            reading.dispose();

            assertThat(events).containsExactly("start p0#1", "end p0#1 failed_over provider_error");
        } finally {
            goOn.countDown();
        }
    }

    // ---- any chain, anything going wrong ----

    private static final class Trouble {
        private final Random random;
        private final int oneIn;

        private Trouble(Random random, int oneIn) {
            this.random = random;
            this.oneIn = oneIn;
        }

        private synchronized void mayStrike(String where) {
            if (oneIn > 0 && random.nextInt(oneIn) == 0) {
                throw new IllegalStateException(where);
            }
        }
    }

    private static Observed sendOverARandomChain(long seed) {
        Random random = new Random(seed);
        boolean streamed = random.nextBoolean();
        Trouble trouble = new Trouble(new Random(seed + 1), random.nextInt(3) == 0 ? 0 : 6 + random.nextInt(20));
        int length = 2 + random.nextInt(3);
        int builtAtLoad = length > 2 ? random.nextInt(length) : -1;
        AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        List<ProviderAdapter> chain = new ArrayList<>();
        BulkheadRegistry bulkheads = oneSlotEach();
        CircuitBreakerRegistry breakers = random.nextBoolean() ? opensAtTheFirstFailure() : CircuitBreakerRegistry.ofDefaults();
        IntStream.range(0, length).forEach(index -> {
            String name = "p" + index;
            List<Optional<UpstreamFailure>> answers = List.of(Optional.empty(), Optional.of(DOWN), Optional.of(DOWN),
                    Optional.of(UpstreamFailure.credentialsMissing("no key")), Optional.of(UpstreamFailure.httpStatus(400, "bad")));
            Provider provider = new Provider(name, random.nextBoolean() ? IGNORES_THE_SEED : Set.of(), answers.get(random.nextInt(answers.size())));
            int firstBuild = random.nextInt(8);
            int buildsMeanwhile = random.nextInt(2) == 0 ? random.nextInt(length) : index;
            AtomicInteger builds = new AtomicInteger();
            chain.add(index == builtAtLoad ? provider : new DeferredProviderAdapter(name, () -> {
                if (builds.incrementAndGet() == 1 && firstBuild == 0) {
                    throw new NoClassDefFoundError(name);
                }
                if (builds.get() == 1 && firstBuild == 1) {
                    throw new IllegalStateException(name);
                }
                if (buildsMeanwhile != index) {
                    now.updateAndGet(instant -> instant.plus(Duration.ofHours(1)));
                    try {
                        callFromAnotherRequest(chain.get(buildsMeanwhile));
                    } catch (Error missingClass) {
                        // the other request's trouble
                    }
                }
                return provider;
            }, now::get, warning -> { }, "not resolved"));
            if (random.nextInt(6) == 0) {
                bulkheads.bulkhead(name).tryAcquirePermission();
            }
        });
        now.set(now.get().plus(Duration.ofHours(1)));
        Routing routing = new Routing(chain.toArray(ProviderAdapter[]::new)) {
            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                trouble.mayStrike("lookup");
                return super.adapterFor(providerName);
            }
        };
        BreakerHintGateway hints = new BreakerHintGateway() {
            @Override
            public void publishOpen(String provider, String model) {
                trouble.mayStrike("publish");
            }

            @Override
            public boolean isHintedOpen(String provider, String model) {
                trouble.mayStrike("hint");
                return false;
            }
        };
        return send(router(routing, breakers, bulkheads, hints), streamed);
    }

    @Test
    void onAnyChainWithProvidersYetToBeBuilt() {
        List<String> unfinished = IntStream.range(0, CHAINS).mapToObj(seed -> {
            Observed observed = sendOverARandomChain(seed);
            return observed.countsOf("start ").equals(observed.countsOf("end ")) ? "" : seed + " " + observed;
        }).filter(line -> !line.isEmpty()).toList();

        assertThat(unfinished.stream().limit(5)).as("%d of %d", unfinished.size(), CHAINS).isEmpty();
    }
}
