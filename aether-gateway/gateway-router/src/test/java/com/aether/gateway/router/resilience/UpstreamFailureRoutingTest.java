package com.aether.gateway.router.resilience;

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
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #187: the chat, streaming and embeddings routers apply one rule
 * to an upstream failure. Each case reports the same failure from the
 * first provider on all three calls and expects the same decision, the
 * same effect on the circuit breaker and the same answer once the whole
 * chain is exhausted.
 */
class UpstreamFailureRoutingTest {

    private static final int MAX_RETRIES_PER_PROVIDER = 1;
    private static final int CALLS_BEFORE_MOVING_ON = MAX_RETRIES_PER_PROVIDER + 1;

    private static final RouteConfig PRIMARY_THEN_FALLBACK = new RouteConfig("alias", List.of(
            new ChainMember("primary", "upstream-a", null),
            new ChainMember("fallback", "upstream-b", null)));

    private record Reported(int status, String code, boolean flaggedRetryable) {

        static Reported status(int status) {
            return new Reported(status, "provider_error", false);
        }

        ProviderResponse.ProviderError asError() {
            return new ProviderResponse.ProviderError(code, "upstream failed", status, flaggedRetryable);
        }

        @Override
        public String toString() {
            return status + " " + code + (flaggedRetryable ? " (flagged retryable by the adapter)" : "");
        }
    }

    static Stream<Reported> failuresAnotherProviderMayNotHave() {
        return Stream.of(
                Reported.status(408),
                Reported.status(429),
                Reported.status(500),
                Reported.status(502),
                Reported.status(503),
                Reported.status(504),
                Reported.status(524),
                Reported.status(529),
                new Reported(502, "provider_unreachable", true),
                new Reported(504, "provider_timeout", true),
                new Reported(502, "provider_invalid_response", true),
                new Reported(502, "provider_connection_lost", true),
                new Reported(409, "model_loading", true));
    }

    static Stream<Reported> failuresOfTheRequestItself() {
        return Stream.of(
                Reported.status(400),
                Reported.status(401),
                Reported.status(403),
                Reported.status(404),
                Reported.status(422));
    }

    /** Fails every call the way it is told to, or answers every call when given no failure. */
    private static final class Provider implements ProviderAdapter {
        private final String name;
        private final Reported failure;
        private final AtomicInteger calls = new AtomicInteger();

        private Provider(String name, Reported failure) {
            this.name = name;
            this.failure = failure;
        }

        static Provider failing(String name, Reported failure) {
            return new Provider(name, failure);
        }

        static Provider healthy(String name) {
            return new Provider(name, null);
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return failure != null ? failure.asError() : new ProviderResponse.Completion(new ChatCompletionResponse(
                    "id-" + name, "chat.completion", 0L, request.model(),
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi from " + name), "stop")), Usage.of(1, 1)));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            calls.incrementAndGet();
            Flux<ProviderResponse.StreamChunk> stream = failure != null
                    ? Flux.error(new ProviderStreamException(failure.status(), failure.code(), "upstream failed", failure.flaggedRetryable()))
                    : Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi from " + name, true));
            return JdkFlowAdapter.publisherToFlowPublisher(stream);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            calls.incrementAndGet();
            return failure != null
                    ? new EmbeddingOutcome.Failure(failure.asError())
                    : new EmbeddingOutcome.Success(new EmbeddingResponse(request.model(), List.of(new Embedding(0, List.of(0.1f))), 1));
        }
    }

    private record Chain(Provider primary, Provider fallback, CircuitBreakerRegistry breakers) {

        static Chain of(Provider primary, Provider fallback) {
            return new Chain(primary, fallback, CircuitBreakerRegistry.ofDefaults());
        }

        private RoutingSource source() {
            Map<String, ProviderAdapter> adapters = Map.of("primary", primary, "fallback", fallback);
            return new RoutingSource() {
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
        }

        ResilientRouter chatRouter() {
            return new ResilientRouter(source(), breakers, BulkheadRegistry.ofDefaults(), new RetryBackoff(1, 5),
                    MAX_RETRIES_PER_PROVIDER, Duration.ofSeconds(5), null);
        }

        ResilientEmbeddingRouter embeddingRouter() {
            return new ResilientEmbeddingRouter(source(), breakers, BulkheadRegistry.ofDefaults(), new RetryBackoff(1, 5),
                    MAX_RETRIES_PER_PROVIDER, Duration.ofSeconds(5), null);
        }

        ProviderResponse chat() {
            return chatRouter().complete(new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), false));
        }

        /** The stream's content, or the failure it ended with. */
        Object stream() {
            var request = new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), true);
            return JdkFlowAdapter.flowPublisherToFlux(chatRouter().stream(request))
                    .map(ProviderResponse.StreamChunk::deltaContent)
                    .cast(Object.class)
                    .onErrorResume(failure -> Flux.just(failure))
                    .blockLast(Duration.ofSeconds(5));
        }

        EmbeddingOutcome embed() {
            return embeddingRouter().embed(new EmbeddingRequest("alias", List.of("hello"), null));
        }

        CircuitBreaker.Metrics primaryBreaker() {
            return breakers.circuitBreaker("primary:upstream-a").getMetrics();
        }
    }

    /**
     * A failing provider is asked once more before the request moves on,
     * except after a timeout: it has already cost the request a whole
     * limit, so the next provider is tried at once.
     */
    private static void assertThePrimaryWasGivenUpOnAndCountedAsFailing(Chain chain, Reported failure) {
        int callsBeforeMovingOn = failure.code().equals("provider_timeout") ? 1 : CALLS_BEFORE_MOVING_ON;
        assertThat(chain.primary().calls.get()).isEqualTo(callsBeforeMovingOn);
        assertThat(chain.fallback().calls.get()).isEqualTo(1);
        assertThat(chain.primaryBreaker().getNumberOfFailedCalls()).isEqualTo(callsBeforeMovingOn);
        assertThat(chain.primaryBreaker().getNumberOfSuccessfulCalls()).isZero();
    }

    private static void assertTheFallbackWasNeverTriedAndThePrimaryIsNotBlamed(Chain chain) {
        assertThat(chain.primary().calls.get()).isEqualTo(1);
        assertThat(chain.fallback().calls.get()).isZero();
        assertThat(chain.primaryBreaker().getNumberOfFailedCalls()).isZero();
        assertThat(chain.primaryBreaker().getNumberOfSuccessfulCalls()).isEqualTo(1);
    }

    @ParameterizedTest
    @MethodSource("failuresAnotherProviderMayNotHave")
    void aChatCompletionFailsOverToTheNextProviderAndTheFailureCountsAgainstTheBreaker(Reported failure) {
        Chain chain = Chain.of(Provider.failing("primary", failure), Provider.healthy("fallback"));

        ProviderResponse response = chain.chat();

        assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                completion -> assertThat(completion.servedByProvider()).isEqualTo("fallback"));
        assertThePrimaryWasGivenUpOnAndCountedAsFailing(chain, failure);
    }

    @ParameterizedTest
    @MethodSource("failuresAnotherProviderMayNotHave")
    void aStreamFailsOverToTheNextProviderBeforeItsFirstChunkAndTheFailureCountsAgainstTheBreaker(Reported failure) {
        Chain chain = Chain.of(Provider.failing("primary", failure), Provider.healthy("fallback"));

        Object ending = chain.stream();

        assertThat(ending).isEqualTo("hi from fallback");
        assertThePrimaryWasGivenUpOnAndCountedAsFailing(chain, failure);
    }

    @ParameterizedTest
    @MethodSource("failuresAnotherProviderMayNotHave")
    void anEmbeddingsRequestFailsOverToTheNextProviderAndTheFailureCountsAgainstTheBreaker(Reported failure) {
        Chain chain = Chain.of(Provider.failing("primary", failure), Provider.healthy("fallback"));

        EmbeddingOutcome outcome = chain.embed();

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Success.class,
                success -> assertThat(success.servedByProvider()).isEqualTo("fallback"));
        assertThePrimaryWasGivenUpOnAndCountedAsFailing(chain, failure);
    }

    @ParameterizedTest
    @MethodSource("failuresOfTheRequestItself")
    void aChatCompletionReturnsTheRequestsOwnFailureWithoutTryingAnotherProvider(Reported failure) {
        Chain chain = Chain.of(Provider.failing("primary", failure), Provider.healthy("fallback"));

        ProviderResponse response = chain.chat();

        assertThat(response).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(failure.status());
            assertThat(error.errorCode()).isEqualTo(failure.code());
        });
        assertTheFallbackWasNeverTriedAndThePrimaryIsNotBlamed(chain);
    }

    @ParameterizedTest
    @MethodSource("failuresOfTheRequestItself")
    void aStreamReturnsTheRequestsOwnFailureWithoutTryingAnotherProvider(Reported failure) {
        Chain chain = Chain.of(Provider.failing("primary", failure), Provider.healthy("fallback"));

        Object ending = chain.stream();

        assertThat(ending).isInstanceOfSatisfying(ProviderStreamException.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(failure.status());
            assertThat(error.errorCode()).isEqualTo(failure.code());
        });
        assertTheFallbackWasNeverTriedAndThePrimaryIsNotBlamed(chain);
    }

    @ParameterizedTest
    @MethodSource("failuresOfTheRequestItself")
    void anEmbeddingsRequestReturnsTheRequestsOwnFailureWithoutTryingAnotherProvider(Reported failure) {
        Chain chain = Chain.of(Provider.failing("primary", failure), Provider.healthy("fallback"));

        EmbeddingOutcome outcome = chain.embed();

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class, failed -> {
            assertThat(failed.error().httpStatus()).isEqualTo(failure.status());
            assertThat(failed.error().errorCode()).isEqualTo(failure.code());
        });
        assertTheFallbackWasNeverTriedAndThePrimaryIsNotBlamed(chain);
    }

    private static final Reported TIMED_OUT = new Reported(504, "provider_timeout", true);

    static Stream<Reported> failuresAnotherProviderMayNotHaveOtherThanATimeout() {
        return failuresAnotherProviderMayNotHave().filter(failure -> !failure.equals(TIMED_OUT));
    }

    /** Issue #193: a chain whose last provider did not answer in time ends as a timeout, not as "no healthy provider". */
    @org.junit.jupiter.api.Test
    void whenTheLastProviderTimedOutTheCallerGetsProviderTimeoutOnAllThreeCalls() {
        Chain chat = Chain.of(Provider.failing("primary", Reported.status(503)), Provider.failing("fallback", TIMED_OUT));
        Chain stream = Chain.of(Provider.failing("primary", Reported.status(503)), Provider.failing("fallback", TIMED_OUT));
        Chain embeddings = Chain.of(Provider.failing("primary", Reported.status(503)), Provider.failing("fallback", TIMED_OUT));

        assertThat(chat.chat()).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(504);
            assertThat(error.errorCode()).isEqualTo("provider_timeout");
            assertThat(error.failoverChain()).containsExactly("primary", "fallback");
        });
        assertThat(stream.stream()).isInstanceOfSatisfying(ProviderStreamException.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(504);
            assertThat(error.errorCode()).isEqualTo("provider_timeout");
        });
        assertThat(embeddings.embed()).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class, failed -> {
            assertThat(failed.error().httpStatus()).isEqualTo(504);
            assertThat(failed.error().errorCode()).isEqualTo("provider_timeout");
            assertThat(failed.error().failoverChain()).containsExactly("primary", "fallback");
        });
    }

    @org.junit.jupiter.api.Test
    void whenAProviderTimedOutButTheLastOneFailedAnotherWayTheCallerGetsNoHealthyProvider() {
        Chain chat = Chain.of(Provider.failing("primary", TIMED_OUT), Provider.failing("fallback", Reported.status(503)));

        assertThat(chat.chat()).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(502);
            assertThat(error.errorCode()).isEqualTo("no_healthy_provider");
        });
    }

    @ParameterizedTest
    @MethodSource("failuresAnotherProviderMayNotHaveOtherThanATimeout")
    void whenEveryProviderFailsTheCallerGetsNoHealthyProviderOnAllThreeCalls(Reported failure) {
        Chain chat = Chain.of(Provider.failing("primary", failure), Provider.failing("fallback", failure));
        Chain stream = Chain.of(Provider.failing("primary", failure), Provider.failing("fallback", failure));
        Chain embeddings = Chain.of(Provider.failing("primary", failure), Provider.failing("fallback", failure));

        assertThat(chat.chat()).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(502);
            assertThat(error.errorCode()).isEqualTo("no_healthy_provider");
            assertThat(error.failoverChain()).containsExactly("primary", "fallback");
        });
        assertThat(stream.stream()).isInstanceOfSatisfying(ProviderStreamException.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(502);
            assertThat(error.errorCode()).isEqualTo("no_healthy_provider");
        });
        assertThat(embeddings.embed()).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class, failed -> {
            assertThat(failed.error().httpStatus()).isEqualTo(502);
            assertThat(failed.error().errorCode()).isEqualTo("no_healthy_provider");
            assertThat(failed.error().failoverChain()).containsExactly("primary", "fallback");
        });
    }
}
