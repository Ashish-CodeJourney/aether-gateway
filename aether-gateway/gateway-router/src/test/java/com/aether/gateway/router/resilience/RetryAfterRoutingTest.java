package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.EndedBy;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the routers do with the wait a provider asks for: it takes the
 * place of the computed backoff before a second try, but only when no
 * other provider can be asked instead; other requests prefer another
 * provider until it has passed, but call this one when there is no other;
 * and a caller nobody could serve is told how long to wait.
 */
class RetryAfterRoutingTest {

    enum Call { CHAT, STREAM, EMBEDDINGS }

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

        Duration elapsed() {
            return Duration.ofNanos(nanos);
        }

        /** The same time for a circuit breaker to read. */
        Clock clock() {
            return new Clock() {
                @Override
                public ZoneId getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(ZoneId zone) {
                    return this;
                }

                @Override
                public Instant instant() {
                    return Instant.EPOCH.plusNanos(nanos);
                }
            };
        }
    }

    /** Fails with each of the given failures in turn, then answers. */
    private static final class Provider implements ProviderAdapter {
        private final String name;
        private final Deque<UpstreamFailure> failures;
        private String callerWithAKeyOfItsOwn;
        private int keyLookups;
        private boolean keyLookupFails;
        private Runnable whenAsked = () -> { };
        private Set<RequestParameter> lacks = Set.of();
        private int calls;

        private Provider(String name, UpstreamFailure... failures) {
            this.name = name;
            this.failures = new ArrayDeque<>(List.of(failures));
        }

        private Optional<UpstreamFailure> next() {
            calls++;
            whenAsked.run();
            return Optional.ofNullable(failures.poll());
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public boolean usesKeyOfCaller(String apiKeyId) {
            keyLookups++;
            if (keyLookupFails) {
                throw new IllegalStateException("the key mappings cannot be read");
            }
            return apiKeyId != null && apiKeyId.equals(callerWithAKeyOfItsOwn);
        }

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            return RequestParameter.askedForBy(request).stream().filter(lacks::contains).collect(java.util.stream.Collectors.toSet());
        }

        Provider without(RequestParameter parameter) {
            lacks = Set.of(parameter);
            return this;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return next().<ProviderResponse>map(UpstreamFailure::asProviderError).orElseGet(() -> new ProviderResponse.Completion(
                    new ChatCompletionResponse("id", "chat.completion", 0L, request.model(),
                            List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), Usage.of(1, 1))));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(next()
                    .map(failure -> Flux.<ProviderResponse.StreamChunk>error(failure.asStreamException()))
                    .orElseGet(() -> Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", true))));
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            return next().<EmbeddingOutcome>map(UpstreamFailure::asEmbeddingFailure).orElseGet(() -> new EmbeddingOutcome.Success(
                    new EmbeddingResponse(request.model(), List.of(new Embedding(0, List.of(0.1f))), 1)));
        }
    }

    /** What a call came to: who served it, or the error it ended with. */
    private record Result(String servedBy, ProviderResponse.ProviderError error, List<String> tried, Optional<EndedBy> endedBy) {
    }

    private static final class Gateway {
        private final Time time = new Time();
        private final List<String> outcomes = new ArrayList<>();
        private final List<String> passedOver = new ArrayList<>();
        private GenerationOptions options = GenerationOptions.NONE;
        private Set<RequestParameter> ignored = Set.of();
        private final CircuitBreakerRegistry breakers;
        private final BulkheadRegistry bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).build());
        private final ResilientRouter chat;
        private final ResilientEmbeddingRouter embeddings;

        private Gateway(Duration maxWait, int retries, Duration budget, Provider... providers) {
            this(CircuitBreakerConfig.ofDefaults(), maxWait, retries, budget, providers);
        }

        private Gateway(CircuitBreakerConfig circuit, Duration maxWait, int retries, Duration budget, Provider... providers) {
            this.breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.from(circuit).clock(time.clock()).build());
            Map<String, ProviderAdapter> adapters = new LinkedHashMap<>();
            Arrays.stream(providers).forEach(provider -> adapters.put(provider.name, provider));
            RouteConfig route = new RouteConfig("alias", adapters.keySet().stream().map(name -> new ChainMember(name, modelOf(name), null)).toList());
            RoutingSource routing = new RoutingSource() {
                @Override
                public Optional<RouteConfig> routeFor(String alias) {
                    return Optional.of(route);
                }

                @Override
                public Optional<ProviderAdapter> adapterFor(String name) {
                    return Optional.of(adapters.get(name));
                }

                @Override
                public Map<String, RouteConfig> allRoutes() {
                    return Map.of("alias", route);
                }
            };
            RetryRules rules = new RetryRules(new RetryBackoff(0, 0), retries, maxWait);
            this.chat = new ResilientRouter(routing, breakers, bulkheads, rules, budget, null, time, passedOver::add);
            this.embeddings = new ResilientEmbeddingRouter(
                    routing, breakers, bulkheads, rules, budget, null, time, passedOver::add);
        }

        void openCircuitOf(String provider) {
            breakers.circuitBreaker(provider + ":" + modelOf(provider)).transitionToForcedOpenState();
        }

        static Gateway of(Provider... providers) {
            return new Gateway(Duration.ofSeconds(10), 1, Duration.ofMinutes(5), providers);
        }

        Result call(Call call) {
            return callAs(null, call);
        }

        Result callAs(String apiKeyId, Call call) {
            return switch (call) {
                case CHAT -> chat(apiKeyId);
                case STREAM -> stream(apiKeyId);
                case EMBEDDINGS -> embed(apiKeyId);
            };
        }

        private ChatCompletionRequest request(String apiKeyId, boolean stream) {
            ChatCompletionRequest request = new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), stream).withOptions(options);
            return apiKeyId == null ? request : request.withAttribution(request.attribution().forApiKey(apiKeyId));
        }

        private Result chat(String apiKeyId) {
            return switch (chat.complete(request(apiKeyId, false), this::observe)) {
                case ProviderResponse.Completion completion -> {
                    ignored = completion.ignoredParameters();
                    yield new Result(completion.servedByProvider(), null, completion.failoverChain(), completion.endedBy());
                }
                case ProviderResponse.ProviderError error -> new Result(null, error, error.failoverChain(), error.endedBy());
                case ProviderResponse.StreamChunk chunk -> throw new AssertionError(chunk);
            };
        }

        private Result stream(String apiKeyId) {
            var stream = (com.aether.gateway.core.domain.AttributedStream) chat.stream(request(apiKeyId, true), this::observe);
            try {
                JdkFlowAdapter.flowPublisherToFlux(stream).blockLast(Duration.ofSeconds(5));
                var route = stream.attribution().orElseThrow();
                ignored = route.ignoredParameters();
                return new Result(route.servedByProvider(), null, route.failoverChain(), route.endedBy());
            } catch (ProviderStreamException failure) {
                var route = stream.attribution().orElseThrow();
                return new Result(null, new ProviderResponse.ProviderError(failure.errorCode(), failure.getMessage(), failure.httpStatus(),
                        failure.retryable(), 1, route.failoverChain(), route.upstreamAttempts(), failure.retryAfter()), route.failoverChain(), route.endedBy());
            }
        }

        private Result embed(String apiKeyId) {
            EmbeddingRequest request = new EmbeddingRequest("alias", List.of("hi"), null);
            return switch (embeddings.embed(apiKeyId == null ? request : request.forApiKey(apiKeyId), this::observe)) {
                case EmbeddingOutcome.Success success -> new Result(success.servedByProvider(), null, success.failoverChain(),
                        Optional.of(new EndedBy(success.servedByProvider(), success.servedModel())));
                case EmbeddingOutcome.Failure failure -> new Result(null, failure.error(), failure.error().failoverChain(), failure.error().endedBy());
            };
        }

        private com.aether.gateway.core.port.ProviderAttemptObserver.InFlightAttempt observe(
                com.aether.gateway.core.domain.ProviderAttempt attempt) {
            return outcome -> outcomes.add(attempt.provider() + " " + outcome.outcome()
                    + outcome.errorType().map(type -> " " + type).orElse("")
                    + outcome.retryAfter().map(wait -> " " + wait).orElse(""));
        }
    }

    private static String modelOf(String provider) {
        return "model-of-" + provider;
    }

    private static EndedBy on(String provider) {
        return new EndedBy(provider, modelOf(provider));
    }

    private static UpstreamFailure failure(int status) {
        return UpstreamFailure.httpStatus(status, "upstream failed");
    }

    private static UpstreamFailure askingToWait(int status, int seconds) {
        return failure(status).withRetryAfter(Optional.of(Duration.ofSeconds(seconds)));
    }

    private static CircuitBreakerConfig opensAtTheFirstFailureFor(Duration open) {
        return CircuitBreakerConfig.custom().minimumNumberOfCalls(1).slidingWindowSize(1).waitDurationInOpenState(open).build();
    }

    private static Provider withoutCredentials(String name) {
        UpstreamFailure missing = UpstreamFailure.credentialsMissing("no key for " + name);
        return new Provider(name, missing, missing, missing);
    }

    @ParameterizedTest
    @EnumSource
    void theOnlyProviderIsAskedAgainAfterTheWaitItAskedFor(Call call) {
        Provider only = new Provider("only", askingToWait(429, 3));
        Gateway gateway = Gateway.of(only);

        assertThat(gateway.call(call).servedBy()).isEqualTo("only");
        assertThat(only.calls).isEqualTo(2);
        assertThat(gateway.time.elapsed()).isEqualTo(Duration.ofSeconds(3));
    }

    @ParameterizedTest
    @EnumSource
    void aProviderThatAsksForAWaitIsNotWaitedForWhileAnotherCanBeCalled(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 4));
        Gateway gateway = Gateway.of(primary, new Provider("fallback"));

        assertThat(gateway.call(call).servedBy()).isEqualTo("fallback");
        assertThat(gateway.time.elapsed()).isZero();
        assertThat(primary.calls).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource
    void itIsWaitedForWhenTheCircuitOfEveryLaterProviderIsOpen(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 4));
        Provider broken = new Provider("broken");
        Gateway gateway = Gateway.of(primary, broken);
        gateway.openCircuitOf("broken");

        assertThat(gateway.call(call).servedBy()).isEqualTo("primary");
        assertThat(gateway.time.elapsed()).isEqualTo(Duration.ofSeconds(4));
        assertThat(broken.calls).isZero();
    }

    @ParameterizedTest
    @EnumSource
    void itIsWaitedForWhenNoLaterProviderHasCredentials(Call call) {
        Gateway gateway = Gateway.of(new Provider("primary", askingToWait(429, 4)), withoutCredentials("keyless"));

        assertThat(gateway.call(call).servedBy()).isEqualTo("primary");
        assertThat(gateway.time.elapsed()).isEqualTo(Duration.ofSeconds(4));
    }

    @ParameterizedTest
    @EnumSource
    void itIsWaitedForWhenEveryLaterProviderIsItselfToBeLeftAlone(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 9), askingToWait(429, 2));
        Provider second = new Provider("second", askingToWait(429, 40));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 1, Duration.ofMinutes(5), primary, second);
        assertThat(gateway.call(call).error()).isNotNull();
        gateway.time.pass(Duration.ofSeconds(9));

        assertThat(gateway.call(call).servedBy()).isEqualTo("primary");
        assertThat(gateway.time.elapsed()).isEqualTo(Duration.ofSeconds(11));
        assertThat(second.calls).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource
    void itIsNotAskedAgainOnceALaterProviderHasBeenCalled(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 4));
        Gateway gateway = Gateway.of(primary, new Provider("fallback", failure(500), failure(500)));

        assertThat(gateway.call(call).error().errorCode()).isEqualTo("no_healthy_provider");
        assertThat(primary.calls).isEqualTo(1);
        assertThat(gateway.time.elapsed()).isZero();
    }

    @ParameterizedTest
    @EnumSource
    void aWaitOfExactlyTheLongestAllowedIsHonoured(Call call) {
        Gateway gateway = Gateway.of(new Provider("only", askingToWait(503, 10)));

        assertThat(gateway.call(call).servedBy()).isEqualTo("only");
        assertThat(gateway.time.elapsed()).isEqualTo(Duration.ofSeconds(10));
    }

    @ParameterizedTest
    @EnumSource
    void aWaitLongerThanTheLongestAllowedMovesOnAtOnce(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 11));
        Gateway gateway = Gateway.of(primary, new Provider("fallback"));

        assertThat(gateway.call(call).servedBy()).isEqualTo("fallback");
        assertThat(primary.calls).isEqualTo(1);
        assertThat(gateway.time.elapsed()).isZero();
    }

    @ParameterizedTest
    @EnumSource
    void aWaitThatWouldUseUpTheRequestsTimeMovesOnAtOnce(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 5));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 1, Duration.ofSeconds(5), primary, new Provider("fallback"));

        assertThat(gateway.call(call).servedBy()).isEqualTo("fallback");
        assertThat(primary.calls).isEqualTo(1);
        assertThat(gateway.time.elapsed()).isZero();
    }

    @ParameterizedTest
    @EnumSource
    void theOnlyProviderIsNotWaitedForLongerThanTheLongestAllowedOrThanTheRequestHasLeft(Call call) {
        Provider tooLong = new Provider("only", askingToWait(429, 11));
        Provider noTimeLeft = new Provider("only", askingToWait(429, 5));

        assertThat(Gateway.of(tooLong).call(call).error()).isNotNull();
        assertThat(new Gateway(Duration.ofSeconds(10), 1, Duration.ofSeconds(5), noTimeLeft).call(call).error()).isNotNull();
        assertThat(tooLong.calls).isEqualTo(1);
        assertThat(noTimeLeft.calls).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource
    void aProviderThatIsNotAskedAgainDoesNotHoldUpTheNextOne(Call call) {
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5),
                new Provider("primary", askingToWait(429, 3)), new Provider("fallback"));

        assertThat(gateway.call(call).servedBy()).isEqualTo("fallback");
        assertThat(gateway.time.elapsed()).isZero();
    }

    @ParameterizedTest
    @EnumSource
    void whenEveryProviderFailedTheCallerIsToldTheShortestWait(Call call) {
        Gateway gateway = Gateway.of(new Provider("primary", askingToWait(429, 40)), new Provider("second", askingToWait(503, 25)),
                new Provider("third", askingToWait(503, 50)));

        ProviderResponse.ProviderError error = gateway.call(call).error();

        assertThat(error.errorCode()).isEqualTo("no_healthy_provider");
        assertThat(error.httpStatus()).isEqualTo(502);
        assertThat(error.retryAfter()).contains(Duration.ofSeconds(25));
    }

    @ParameterizedTest
    @EnumSource
    void whatCountsIsTheLastThingEachProviderSaid(Call call) {
        Gateway gateway = Gateway.of(new Provider("primary", askingToWait(429, 2), askingToWait(429, 30)));

        assertThat(gateway.call(call).error().retryAfter()).contains(Duration.ofSeconds(30));
        assertThat(gateway.time.elapsed()).isEqualTo(Duration.ofSeconds(2));
    }

    @ParameterizedTest
    @EnumSource
    void theCallerIsNotToldToWaitWhenAProviderFailedWithoutSayingForHowLong(Call call) {
        assertThat(Gateway.of(new Provider("primary", askingToWait(429, 30)), new Provider("fallback", failure(500), failure(500)))
                .call(call).error().retryAfter()).isEmpty();
        assertThat(Gateway.of(new Provider("primary", failure(500), failure(500)), new Provider("fallback", askingToWait(429, 30)))
                .call(call).error().retryAfter()).isEmpty();
        assertThat(Gateway.of(new Provider("primary", askingToWait(429, 30)), new Provider("fallback", UpstreamFailure.timedOut("slow")))
                .call(call).error().retryAfter()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void theCallerIsToldToWaitWhateverStatusTheProviderAskedForItWith(Call call) {
        assertThat(Gateway.of(new Provider("primary", askingToWait(500, 30))).call(call).error().retryAfter()).contains(Duration.ofSeconds(30));
    }

    @ParameterizedTest
    @EnumSource
    void aProviderThatCouldNotBeCalledSaysNothingAboutTheWait(Call call) {
        Provider first = new Provider("first", askingToWait(429, 30));
        Provider last = new Provider("last", askingToWait(429, 30));
        Gateway openLast = Gateway.of(first, new Provider("broken"));
        openLast.openCircuitOf("broken");
        Gateway openFirst = Gateway.of(new Provider("broken"), last);
        openFirst.openCircuitOf("broken");

        assertThat(openLast.call(call).error().retryAfter()).contains(Duration.ofSeconds(30));
        assertThat(openFirst.call(call).error().retryAfter()).contains(Duration.ofSeconds(30));
    }

    @ParameterizedTest
    @EnumSource
    void aRefusedKeySaysNothingAboutTheWaitWhereverItStandsInTheRoute(Call call) {
        List.of(401, 403).forEach(status -> {
            UpstreamFailure refused = UpstreamFailure.credentialsRefused(status);

            assertThat(Gateway.of(new Provider("primary", askingToWait(429, 20)), new Provider("fallback", refused, refused))
                    .call(call).error().retryAfter()).contains(Duration.ofSeconds(20));
            assertThat(Gateway.of(new Provider("primary", refused, refused), new Provider("fallback", askingToWait(429, 20)))
                    .call(call).error().retryAfter()).contains(Duration.ofSeconds(20));
        });
    }

    @ParameterizedTest
    @EnumSource
    void whatAProviderFailedWithLastDecidesNotWhatItFailedWithBefore(Call call) {
        assertThat(Gateway.of(new Provider("only", failure(500), askingToWait(429, 30))).call(call).error().retryAfter())
                .contains(Duration.ofSeconds(30));
        assertThat(Gateway.of(new Provider("only", askingToWait(429, 2), failure(500))).call(call).error().retryAfter()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void aTerminalFailureNeverCarriesAWaitEvenWhenItsAdapterReportsOne(Call call) {
        ProviderResponse.ProviderError error = Gateway.of(new Provider("primary", askingToWait(429, 30)), new Provider("fallback", askingToWait(400, 5)))
                .call(call).error();

        assertThat(error.httpStatus()).isEqualTo(400);
        assertThat(error.retryAfter()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void otherRequestsPassOverTheProviderUntilTheWaitIsOver(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 4));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), primary, new Provider("fallback"));
        gateway.call(call);

        gateway.time.pass(Duration.ofMillis(3999));
        assertThat(gateway.call(call).servedBy()).isEqualTo("fallback");
        assertThat(primary.calls).isEqualTo(1);

        gateway.time.pass(Duration.ofMillis(1));
        assertThat(gateway.call(call).servedBy()).isEqualTo("primary");
    }

    @ParameterizedTest
    @EnumSource
    void aProviderIsLeftAloneNoLongerThanTheLongestWait(Call call) {
        Gateway gateway = Gateway.of(new Provider("primary", askingToWait(429, 3600)), new Provider("fallback"));
        gateway.call(call);

        gateway.time.pass(Duration.ofSeconds(10));

        assertThat(gateway.call(call).servedBy()).isEqualTo("primary");
    }

    @ParameterizedTest
    @EnumSource
    void theOnlyProviderIsCalledAlthoughItAskedAnEarlierRequestToWait(Call call) {
        Provider only = new Provider("only", askingToWait(429, 8));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), only);
        gateway.call(call);

        assertThat(gateway.call(call).servedBy()).isEqualTo("only");
        assertThat(gateway.time.elapsed()).isZero();
        assertThat(gateway.passedOver).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void aProviderToBeLeftAloneIsCalledWhenNoOtherCanBe(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 8));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), primary, new Provider("fallback"));
        gateway.call(call);
        gateway.openCircuitOf("fallback");

        assertThat(gateway.call(call).servedBy()).isEqualTo("primary");
        assertThat(gateway.passedOver).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void aProviderToBeLeftAloneIsCalledBeforeTheRequestIsGivenUp(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 8));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), primary,
                new Provider("fallback", failure(500), failure(500)));
        assertThat(gateway.call(call).error()).isNotNull();

        assertThat(gateway.call(call).servedBy()).isEqualTo("primary");
    }

    @ParameterizedTest
    @EnumSource
    void theCallerIsToldTheWaitTheProviderAskedForNotTheShorterOneItIsLeftAloneFor(Call call) {
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), new Provider("only", askingToWait(429, 3600)));
        assertThat(gateway.call(call).error().retryAfter()).contains(Duration.ofSeconds(3600));
        gateway.openCircuitOf("only");
        gateway.time.pass(Duration.ofSeconds(4));

        assertThat(gateway.call(call).error().retryAfter()).contains(Duration.ofSeconds(3596));
    }

    @ParameterizedTest
    @EnumSource
    void eachRequestServedElsewhereBecauseOfAWaitIsCounted(Call call) {
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5),
                new Provider("primary", askingToWait(429, 8)), new Provider("fallback"));
        gateway.call(call);
        assertThat(gateway.passedOver).isEmpty();

        gateway.call(call);
        gateway.call(call);

        assertThat(gateway.passedOver).containsExactly("primary", "primary");
    }

    @ParameterizedTest
    @EnumSource
    void whoseKeyACallUsesIsLookedUpOnceBeforeAnyProviderIsCalled(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 4), askingToWait(429, 4));
        Provider fallback = new Provider("fallback", askingToWait(429, 4));
        Gateway gateway = Gateway.of(primary, fallback);

        gateway.callAs("key", call);

        assertThat(primary.keyLookups).isEqualTo(1);
        assertThat(fallback.keyLookups).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource
    void aFailureToLookItUpDoesNotStopTheRequestFromFailingOver(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 4));
        primary.keyLookupFails = true;

        assertThat(Gateway.of(primary, new Provider("fallback")).callAs("key", call).servedBy()).isEqualTo("fallback");
    }

    @ParameterizedTest
    @EnumSource
    void aLongestWaitOfZeroNeitherWaitsNorLeavesTheProviderAlone(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 1));
        Gateway gateway = new Gateway(Duration.ZERO, 1, Duration.ofMinutes(5), primary, new Provider("fallback"));

        assertThat(gateway.call(call).servedBy()).isEqualTo("fallback");
        assertThat(gateway.call(call).servedBy()).isEqualTo("primary");
    }

    @ParameterizedTest
    @EnumSource
    void aLimitOnACallersOwnKeyIsNoReasonToKeepOthersFromTheProviderNorTheOtherWayRound(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 9), askingToWait(429, 9));
        primary.callerWithAKeyOfItsOwn = "key-byok";
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), primary, new Provider("fallback"));

        assertThat(gateway.callAs("key-byok", call).servedBy()).isEqualTo("fallback");
        assertThat(gateway.callAs("key-other", call).servedBy()).isEqualTo("fallback");
        assertThat(primary.calls).as("the provider's own key was still tried").isEqualTo(2);
        assertThat(gateway.callAs("key-other", call).servedBy()).isEqualTo("fallback");
        assertThat(primary.calls).as("and is now left alone").isEqualTo(2);
        assertThat(gateway.callAs("key-byok", call).servedBy()).isEqualTo("primary");
    }

    @ParameterizedTest
    @EnumSource
    void theAttemptObserverSeesTheWaitAndThePassingOver(Call call) {
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5),
                new Provider("primary", askingToWait(429, 4)), new Provider("fallback"));

        gateway.call(call);
        gateway.time.pass(Duration.ofSeconds(1));
        gateway.call(call);

        assertThat(gateway.outcomes).containsExactly(
                "primary failed_over provider_error PT4S", "fallback served",
                "primary failed_over " + AttemptOutcome.WAITING_RETRY_AFTER + " PT3S", "fallback served");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anObserverThatFailsDoesNotFailTheEmbeddingsItWatches(boolean whenAnAttemptStarts) {
        Gateway gateway = Gateway.of(new Provider("primary", failure(503), failure(503)), new Provider("fallback"));

        EmbeddingOutcome outcome = gateway.embeddings.embed(new EmbeddingRequest("alias", List.of("hi"), null), attempt -> {
            if (whenAnAttemptStarts) {
                throw new IllegalStateException("observer broke");
            }
            return ended -> {
                throw new IllegalStateException("observer broke");
            };
        });

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Success.class,
                success -> assertThat(success.servedByProvider()).isEqualTo("fallback"));
    }

    @ParameterizedTest
    @EnumSource
    void theWaitIsTakenFromTheRequestsTime(Call call) {
        Provider only = new Provider("only", askingToWait(429, 3), askingToWait(429, 3), askingToWait(429, 3));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 3, Duration.ofSeconds(8), only);

        assertThat(gateway.call(call).error()).isNotNull();
        assertThat(only.calls).isEqualTo(3);
        assertThat(gateway.time.elapsed()).isEqualTo(Duration.ofSeconds(6));
    }

    @ParameterizedTest
    @EnumSource
    void onTheWallClockTheWaitIsReallyWaited(Call call) {
        Provider primary = new Provider("primary", failure(429).withRetryAfter(Optional.of(Duration.ofMillis(150))));
        Map<String, ProviderAdapter> adapters = Map.of("primary", primary);
        RouteConfig route = new RouteConfig("alias", List.of(new ChainMember("primary", "m", null)));
        RoutingSource routing = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.of(route);
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String name) {
                return Optional.ofNullable(adapters.get(name));
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of("alias", route);
            }
        };
        RetryBackoff backoff = new RetryBackoff(0, 0);
        long started = System.nanoTime();

        boolean answered = switch (call) {
            case CHAT -> new ResilientRouter(routing, CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(), backoff, 1,
                    UpstreamTimeouts.DEFAULTS, null).complete(new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), false))
                    instanceof ProviderResponse.Completion;
            case STREAM -> JdkFlowAdapter.flowPublisherToFlux(new ResilientRouter(routing, CircuitBreakerRegistry.ofDefaults(),
                    BulkheadRegistry.ofDefaults(), backoff, 1, UpstreamTimeouts.DEFAULTS, null)
                    .stream(new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), true))).blockLast() != null;
            case EMBEDDINGS -> new ResilientEmbeddingRouter(routing, CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(), backoff, 1,
                    UpstreamTimeouts.DEFAULTS, null).embed(new EmbeddingRequest("alias", List.of("hi"), null)) instanceof EmbeddingOutcome.Success;
        };

        assertThat(answered).isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofMillis(150));
    }

    @ParameterizedTest
    @EnumSource
    void aProviderLeftForLastIsRecordedWhereItWasCalled(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 8), failure(500));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), primary,
                new Provider("fallback", failure(500), failure(500), failure(500)));
        gateway.call(call);

        Result failed = gateway.call(call);
        Result served = gateway.call(call);

        assertThat(failed.tried()).containsExactly("fallback", "primary");
        assertThat(failed.error().upstreamAttempts()).isEqualTo(2);
        assertThat(failed.endedBy()).contains(on("primary"));
        assertThat(served.servedBy()).isEqualTo("primary");
        assertThat(served.tried()).containsExactly("fallback", "primary");
        assertThat(served.endedBy()).contains(on("primary"));
    }

    @ParameterizedTest
    @EnumSource
    void aTerminalFailureOfAProviderLeftForLastIsThatProviders(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 8), failure(400));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), primary,
                new Provider("fallback", failure(500), failure(500)));
        gateway.call(call);

        Result refused = gateway.call(call);

        assertThat(refused.error().httpStatus()).isEqualTo(400);
        assertThat(refused.tried()).containsExactly("fallback", "primary");
        assertThat(refused.endedBy()).contains(on("primary"));
    }

    @ParameterizedTest
    @EnumSource
    void aProviderTheRequestComesBackToIsRecordedAgain(Call call) {
        Gateway gateway = Gateway.of(new Provider("primary", askingToWait(429, 4)), new Provider("broken"));
        gateway.openCircuitOf("broken");

        Result served = gateway.call(call);

        assertThat(served.tried()).containsExactly("primary", "broken", "primary");
        assertThat(served.endedBy()).contains(on("primary"));
    }

    @ParameterizedTest
    @EnumSource
    void aProviderThatIsOnlyPassedOverWasNotTried(Call call) {
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5),
                new Provider("primary", askingToWait(429, 8)), new Provider("fallback"));
        assertThat(gateway.call(call).tried()).containsExactly("primary", "fallback");

        assertThat(gateway.call(call).tried()).containsExactly("fallback");
    }

    @ParameterizedTest
    @EnumSource
    void whenEveryProviderFailedTheRequestEndedOnTheLastOneThatWasCalled(Call call) {
        Gateway gateway = Gateway.of(new Provider("primary", failure(500), failure(500)), new Provider("broken"));
        gateway.openCircuitOf("broken");

        assertThat(gateway.call(call).endedBy()).contains(on("primary"));
        gateway.openCircuitOf("primary");
        assertThat(gateway.call(call).endedBy()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void aProviderPassedOverIsCountedWhereverItStandsInTheRoute(Call call) {
        Gateway middle = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), new Provider("first", failure(500), failure(500)),
                new Provider("held", askingToWait(429, 8)), new Provider("third"));
        middle.call(call);
        assertThat(middle.passedOver).isEmpty();

        assertThat(middle.call(call).servedBy()).isEqualTo("third");
        assertThat(middle.passedOver).containsExactly("held");
    }

    @ParameterizedTest
    @EnumSource
    void theLastProviderIsPassedOverOnlyWhenTheRequestGoesBackToAnother(Call call) {
        Gateway comesBack = Gateway.of(new Provider("first", failure(500), failure(500), askingToWait(429, 2)),
                new Provider("held", askingToWait(429, 40)));
        Gateway calledInItsPlace = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5),
                new Provider("first", failure(500), failure(500)), new Provider("held", askingToWait(429, 9)));

        comesBack.call(call);
        assertThat(comesBack.call(call).servedBy()).isEqualTo("first");
        assertThat(comesBack.passedOver).containsExactly("held");
        calledInItsPlace.call(call);
        assertThat(calledInItsPlace.call(call).servedBy()).isEqualTo("held");
        assertThat(calledInItsPlace.passedOver).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void aProviderWhoseCircuitItsAnswerOpenedIsNotWaitedFor(Call call) {
        Provider only = new Provider("only", askingToWait(429, 9));
        Gateway gateway = new Gateway(opensAtTheFirstFailureFor(Duration.ofSeconds(60)), Duration.ofSeconds(10), 1, Duration.ofMinutes(5), only);

        assertThat(gateway.call(call).error().retryAfter()).contains(Duration.ofSeconds(9));
        assertThat(gateway.time.elapsed()).isZero();
        assertThat(gateway.outcomes).containsExactly("only failed provider_error PT9S");
    }

    @ParameterizedTest
    @EnumSource
    void aRequestDoesNotComeBackToAProviderWhoseCircuitItsAnswerOpened(Call call) {
        Gateway gateway = new Gateway(opensAtTheFirstFailureFor(Duration.ofSeconds(60)), Duration.ofSeconds(10), 1, Duration.ofMinutes(5),
                new Provider("primary", askingToWait(429, 9)), new Provider("broken"));
        gateway.openCircuitOf("broken");

        assertThat(gateway.call(call).tried()).containsExactly("primary", "broken");
        assertThat(gateway.time.elapsed()).isZero();
    }

    @ParameterizedTest
    @EnumSource
    void aWaitThatOutlastsTheOpenCircuitIsMade(Call call) {
        Provider only = new Provider("only", failure(429).withRetryAfter(Optional.of(Duration.ofMillis(60))));
        Gateway gateway = new Gateway(opensAtTheFirstFailureFor(Duration.ofMillis(50)), Duration.ofSeconds(10), 1, Duration.ofMinutes(5), only);

        gateway.call(call);

        assertThat(gateway.time.elapsed()).isEqualTo(Duration.ofMillis(60));
    }

    /** The circuit is open for 5s and lets a call through after that, not at that. */
    @ParameterizedTest
    @EnumSource
    void aWaitExactlyAsLongAsTheCircuitIsOpenIsNotLongEnough(Call call) {
        Provider exactly = new Provider("only", askingToWait(429, 5));
        Provider longer = new Provider("only", failure(429).withRetryAfter(Optional.of(Duration.ofMillis(5001))));

        Gateway tooEarly = opensAtTheFirstFailure(exactly);
        Gateway inTime = opensAtTheFirstFailure(longer);

        assertThat(tooEarly.call(call).error()).isNotNull();
        assertThat(tooEarly.time.elapsed()).isZero();
        assertThat(inTime.call(call).servedBy()).isEqualTo("only");
        assertThat(inTime.time.elapsed()).isEqualTo(Duration.ofMillis(5001));
    }

    /** The circuit has been open for as long as the others took, so what is left of the wait is compared with what is left of that. */
    @ParameterizedTest
    @EnumSource
    void theTimeTheOtherProvidersTookCountsForTheWaitAndForTheOpenCircuitAlike(Call call) {
        Provider keyless = withoutCredentials("keyless");
        Gateway gateway = opensAtTheFirstFailure(new Provider("primary", askingToWait(429, 6)), keyless);
        keyless.whenAsked = () -> gateway.time.pass(Duration.ofSeconds(2));

        assertThat(gateway.call(call).servedBy()).isEqualTo("primary");
        assertThat(gateway.time.elapsed()).isEqualTo(Duration.ofSeconds(6));
    }

    /** Another request's failure opens the circuit while this one asks the other providers. */
    @ParameterizedTest
    @EnumSource
    void aRequestDoesNotComeBackToAProviderWhoseCircuitWasOpenedMeanwhile(Call call) {
        assertThat(comingBackAfterItsCircuitOpenedWith(Duration.ofSeconds(9), call).elapsed()).isZero();
        assertThat(comingBackAfterItsCircuitOpenedWith(Duration.ofSeconds(5), call).elapsed()).isZero();
        assertThat(comingBackAfterItsCircuitOpenedWith(Duration.ofMillis(4999), call).elapsed()).isEqualTo(Duration.ofSeconds(5));
    }

    /** The provider asked for 5s. */
    private static Time comingBackAfterItsCircuitOpenedWith(Duration openTime, Call call) {
        Provider keyless = withoutCredentials("keyless");
        CircuitBreakerConfig circuit = CircuitBreakerConfig.custom().waitDurationInOpenState(openTime).build();
        Gateway gateway = new Gateway(circuit, Duration.ofSeconds(10), 1, Duration.ofMinutes(5), new Provider("primary", askingToWait(429, 5)), keyless);
        keyless.whenAsked = () -> gateway.breakers.circuitBreaker("primary:" + modelOf("primary")).transitionToOpenState();
        gateway.call(call);
        return gateway.time;
    }

    @ParameterizedTest
    @EnumSource
    void aRequestDoesNotComeBackToAProviderWhoseSlotsWereTakenMeanwhile(Call call) {
        Provider keyless = withoutCredentials("keyless");
        Gateway gateway = Gateway.of(new Provider("primary", askingToWait(429, 5)), keyless);
        keyless.whenAsked = () -> gateway.bulkheads.bulkhead("primary").tryAcquirePermission();

        assertThat(gateway.call(call).error()).isNotNull();
        assertThat(gateway.time.elapsed()).isZero();
    }

    /** To wait and ask again is a retry, whether or not other providers were tried in between. */
    @ParameterizedTest
    @EnumSource
    void withoutRetriesNoProviderIsWaitedForNorComeBackTo(Call call) {
        Provider only = new Provider("only", askingToWait(429, 3));
        Provider primary = new Provider("primary", askingToWait(429, 3));
        Gateway alone = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), only);
        Gateway chain = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), primary, withoutCredentials("keyless"));

        assertThat(alone.call(call).error().retryAfter()).contains(Duration.ofSeconds(3));
        assertThat(chain.call(call).error()).isNotNull();

        assertThat(only.calls).isEqualTo(1);
        assertThat(primary.calls).isEqualTo(1);
        assertThat(alone.time.elapsed()).isZero();
        assertThat(chain.time.elapsed()).isZero();
    }

    private static Gateway opensAtTheFirstFailure(Provider... providers) {
        return new Gateway(opensAtTheFirstFailureFor(Duration.ofSeconds(5)), Duration.ofSeconds(10), 1, Duration.ofMinutes(5), providers);
    }

    @ParameterizedTest
    @EnumSource
    void aProviderWithNoFreeSlotIsNotWaitedFor(Call call) {
        Provider only = new Provider("only", askingToWait(429, 9));
        Gateway gateway = Gateway.of(only);
        Bulkhead slots = gateway.bulkheads.bulkhead("only");
        slots.getEventPublisher().onCallFinished(slotGivenBack -> slots.tryAcquirePermission());

        assertThat(gateway.call(call).error()).isNotNull();
        assertThat(gateway.time.elapsed()).isZero();
    }

    @ParameterizedTest
    @EnumSource
    void theLastWaitAProviderAskedForReplacesALongerOneItAskedForBefore(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 72000), askingToWait(429, 1));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), primary);
        gateway.call(call);
        gateway.call(call);
        gateway.openCircuitOf("primary");

        assertThat(gateway.call(call).error().retryAfter()).contains(Duration.ofSeconds(1));
        gateway.time.pass(Duration.ofSeconds(1));
        assertThat(gateway.call(call).error().retryAfter()).as("and it is left alone no longer than that").isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void aLaterFailureWithoutAWaitLeavesTheEarlierWaitInPlace(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 8), failure(500));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), primary, new Provider("fallback", failure(500), failure(500)));
        gateway.call(call);
        gateway.call(call);

        gateway.call(call);

        assertThat(gateway.passedOver).containsExactly("primary", "primary");
    }

    private static final GenerationOptions SEEDED = GenerationOptions.NONE.withSeed(7L);

    @ParameterizedTest
    @EnumSource(names = {"CHAT", "STREAM"})
    void aProviderAStrictRequestCannotUseIsNotCountedAsPassedOverForItsWait(Call call) {
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5),
                new Provider("primary", askingToWait(429, 8)).without(RequestParameter.SEED), new Provider("fallback"));
        gateway.call(call);
        gateway.outcomes.clear();
        gateway.options = SEEDED.withStrict(true);

        Result served = gateway.call(call);

        assertThat(served.tried()).containsExactly("fallback");
        assertThat(served.endedBy()).contains(on("fallback"));
        assertThat(gateway.outcomes).containsExactly("fallback served");
        assertThat(gateway.passedOver).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(names = {"CHAT", "STREAM"})
    void aProviderToBeLeftAloneIsCalledWhenAStrictRequestCanUseNoOther(Call call) {
        Provider primary = new Provider("primary", askingToWait(429, 8));
        Gateway gateway = new Gateway(Duration.ofSeconds(10), 0, Duration.ofMinutes(5), primary,
                new Provider("fallback").without(RequestParameter.SEED));
        gateway.call(call);
        gateway.options = SEEDED.withStrict(true);

        Result served = gateway.call(call);

        assertThat(served.tried()).containsExactly("primary");
        assertThat(primary.calls).isEqualTo(2);
        assertThat(gateway.passedOver).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(names = {"CHAT", "STREAM"})
    void whatAProviderIgnoresIsStillReportedWhenTheRequestComesBackToIt(Call call) {
        Gateway gateway = Gateway.of(new Provider("primary", askingToWait(429, 4)).without(RequestParameter.SEED), new Provider("broken"));
        gateway.openCircuitOf("broken");
        gateway.options = SEEDED;

        Result served = gateway.call(call);

        assertThat(served.tried()).containsExactly("primary", "broken", "primary");
        assertThat(gateway.ignored).containsExactly(RequestParameter.SEED);
    }
}
