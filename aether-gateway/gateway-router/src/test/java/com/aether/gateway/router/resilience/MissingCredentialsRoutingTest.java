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
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.credentials.CredentialsMissingProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #198: a provider whose credentials are missing does not end the
 * chain. On chat, streaming and embeddings alike the attempt is recorded
 * as {@code provider_credentials_missing}, it is not retried, the next
 * provider is tried, and the provider's circuit breaker records neither
 * a failure nor a success, because nothing was called. When it was the
 * last provider the caller gets {@code 401 provider_credentials_missing}.
 */
class MissingCredentialsRoutingTest {

    private static final String REASON = "No credentials configured for provider 'keyless'";

    private static final class Provider implements ProviderAdapter {
        private final String name;
        private final ProviderResponse.ProviderError failure;
        private final AtomicInteger calls = new AtomicInteger();

        private Provider(String name, ProviderResponse.ProviderError failure) {
            this.name = name;
            this.failure = failure;
        }

        static Provider healthy(String name) {
            return new Provider(name, null);
        }

        static Provider unreachable(String name) {
            return new Provider(name, UpstreamFailure.unreachable("connection refused").asProviderError());
        }

        /** The shape Bedrock and Vertex answer with when a credential source finds nothing at call time. */
        static Provider findingNoCredentialsAtCallTime(String name) {
            return new Provider(name, UpstreamFailure.credentialsMissing("No AWS credentials configured for provider '" + name + "'").asProviderError());
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return failure != null ? failure : new ProviderResponse.Completion(new ChatCompletionResponse(
                    "id-" + name, "chat.completion", 0L, request.model(),
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi from " + name), "stop")), Usage.of(1, 1)));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            calls.incrementAndGet();
            Flux<ProviderResponse.StreamChunk> stream = failure != null
                    ? Flux.error(new ProviderStreamException(failure.httpStatus(), failure.errorCode(), failure.message(), failure.retryable()))
                    : Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi from " + name, true));
            return JdkFlowAdapter.publisherToFlowPublisher(stream);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            calls.incrementAndGet();
            return failure != null
                    ? new EmbeddingOutcome.Failure(failure)
                    : new EmbeddingOutcome.Success(new EmbeddingResponse(request.model(), List.of(new Embedding(0, List.of(0.1f))), 1));
        }
    }

    private static final class Chain {
        private final Map<String, ProviderAdapter> adapters = new LinkedHashMap<>();
        private final RouteConfig route;
        private final CircuitBreakerRegistry breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(5).minimumNumberOfCalls(3).failureRateThreshold(50).build());
        private final RecordingAttemptObserver attempts = new RecordingAttemptObserver();

        Chain(ProviderAdapter... members) {
            List.of(members).forEach(member -> adapters.put(member.providerName(), member));
            route = new RouteConfig("alias", adapters.keySet().stream()
                    .map(name -> new ChainMember(name, "model-of-" + name, null)).toList());
        }

        private RoutingSource source() {
            return new RoutingSource() {
                @Override
                public Optional<RouteConfig> routeFor(String alias) {
                    return alias.equals(route.alias()) ? Optional.of(route) : Optional.empty();
                }

                @Override
                public Optional<ProviderAdapter> adapterFor(String providerName) {
                    return Optional.ofNullable(adapters.get(providerName));
                }

                @Override
                public Map<String, RouteConfig> allRoutes() {
                    return Map.of(route.alias(), route);
                }
            };
        }

        private ResilientRouter chatRouter() {
            return new ResilientRouter(source(), breakers, BulkheadRegistry.ofDefaults(), new RetryBackoff(1, 5), 1, Duration.ofSeconds(5), null);
        }

        ProviderResponse chat() {
            return chatRouter().complete(new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), false), attempts);
        }

        Object stream() {
            var request = new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), true);
            return JdkFlowAdapter.flowPublisherToFlux(chatRouter().stream(request, attempts))
                    .map(ProviderResponse.StreamChunk::deltaContent)
                    .cast(Object.class)
                    .onErrorResume(failure -> Flux.just(failure))
                    .blockLast(Duration.ofSeconds(5));
        }

        EmbeddingOutcome embed() {
            return new ResilientEmbeddingRouter(source(), breakers, BulkheadRegistry.ofDefaults(), new RetryBackoff(1, 5), 1,
                    Duration.ofSeconds(5), null).embed(new EmbeddingRequest("alias", List.of("hello"), null));
        }

        CircuitBreaker breakerOf(String provider) {
            return breakers.circuitBreaker(provider + ":model-of-" + provider);
        }
    }

    private static ProviderAdapter keyless() {
        return new CredentialsMissingProviderAdapter("keyless");
    }

    private static void assertNothingWasRecordedOn(CircuitBreaker breaker) {
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(breaker.getMetrics().getNumberOfSuccessfulCalls()).isZero();
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void aChatCompletionMovesPastAProviderWithNoCredentialsAndRecordsWhy() {
        Provider fallback = Provider.healthy("fallback");
        Chain chain = new Chain(keyless(), fallback);

        ProviderResponse response = chain.chat();

        assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class, completion -> {
            assertThat(completion.servedByProvider()).isEqualTo("fallback");
            assertThat(completion.failoverChain()).containsExactly("keyless", "fallback");
        });
        assertThat(chain.attempts.events()).containsExactly(
                "start keyless#1", "end keyless#1 failed_over provider_credentials_missing",
                "start fallback#2", "end fallback#2 served");
        assertNothingWasRecordedOn(chain.breakerOf("keyless"));
    }

    @Test
    void aStreamMovesPastAProviderWithNoCredentialsAndRecordsWhy() {
        Chain chain = new Chain(keyless(), Provider.healthy("fallback"));

        Object ending = chain.stream();

        assertThat(ending).isEqualTo("hi from fallback");
        assertThat(chain.attempts.events()).containsExactly(
                "start keyless#1", "end keyless#1 failed_over provider_credentials_missing",
                "start fallback#2", "end fallback#2 served");
        assertNothingWasRecordedOn(chain.breakerOf("keyless"));
    }

    @Test
    void anEmbeddingsRequestMovesPastAProviderWithNoCredentials() {
        Chain chain = new Chain(keyless(), Provider.healthy("fallback"));

        EmbeddingOutcome outcome = chain.embed();

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Success.class, success -> {
            assertThat(success.servedByProvider()).isEqualTo("fallback");
            assertThat(success.failoverChain()).containsExactly("keyless", "fallback");
        });
        assertNothingWasRecordedOn(chain.breakerOf("keyless"));
    }

    @Test
    void aProviderThatFindsNoCredentialsAtCallTimeIsTriedOnceThenPassedOverTheSameWay() {
        Provider noSource = Provider.findingNoCredentialsAtCallTime("bedrock");
        Chain chat = new Chain(noSource, Provider.healthy("fallback"));
        Chain stream = new Chain(Provider.findingNoCredentialsAtCallTime("bedrock"), Provider.healthy("fallback"));
        Chain embeddings = new Chain(Provider.findingNoCredentialsAtCallTime("bedrock"), Provider.healthy("fallback"));

        assertThat(chat.chat()).isInstanceOf(ProviderResponse.Completion.class);
        assertThat(stream.stream()).isEqualTo("hi from fallback");
        assertThat(embeddings.embed()).isInstanceOf(EmbeddingOutcome.Success.class);

        assertThat(noSource.calls.get()).isEqualTo(1);
        assertThat(chat.attempts.events()).contains("end bedrock#1 failed_over provider_credentials_missing");
        assertNothingWasRecordedOn(chat.breakerOf("bedrock"));
        assertNothingWasRecordedOn(stream.breakerOf("bedrock"));
        assertNothingWasRecordedOn(embeddings.breakerOf("bedrock"));
    }

    @Test
    void whenTheLastProviderHasNoCredentialsTheCallerIsToldSoOnAllThreeCalls() {
        Chain chat = new Chain(Provider.unreachable("primary"), keyless());
        Chain stream = new Chain(Provider.unreachable("primary"), keyless());
        Chain embeddings = new Chain(Provider.unreachable("primary"), keyless());

        assertThat(chat.chat()).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(401);
            assertThat(error.errorCode()).isEqualTo("provider_credentials_missing");
            assertThat(error.message()).isEqualTo(REASON);
            assertThat(error.failoverChain()).containsExactly("primary", "keyless");
        });
        assertThat(chat.attempts.events()).endsWith("end keyless#3 failed provider_credentials_missing");
        assertThat(stream.stream()).isInstanceOfSatisfying(ProviderStreamException.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(401);
            assertThat(error.errorCode()).isEqualTo("provider_credentials_missing");
        });
        assertThat(stream.attempts.events()).endsWith("end keyless#3 failed provider_credentials_missing");
        assertThat(embeddings.embed()).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class, failed -> {
            assertThat(failed.error().httpStatus()).isEqualTo(401);
            assertThat(failed.error().errorCode()).isEqualTo("provider_credentials_missing");
            assertThat(failed.error().failoverChain()).containsExactly("primary", "keyless");
        });
    }

    @Test
    void aProviderWithNoCredentialsBeforeFailingOnesStillEndsInNoHealthyProvider() {
        Chain chain = new Chain(keyless(), Provider.unreachable("fallback"));

        assertThat(chain.chat()).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(502);
            assertThat(error.errorCode()).isEqualTo("no_healthy_provider");
            assertThat(error.failoverChain()).containsExactly("keyless", "fallback");
        });
    }

    @Test
    void theBreakerNeverOpensOnMissingCredentialsSoTheRealCauseStaysVisible() {
        Chain chain = new Chain(keyless(), Provider.healthy("fallback"));

        IntStream.range(0, 10).forEach(request -> {
            chain.chat();
            chain.stream();
            chain.embed();
        });

        assertNothingWasRecordedOn(chain.breakerOf("keyless"));
        assertThat(chain.attempts.events()).doesNotContain("end keyless#1 failed_over circuit_open");
        assertThat(chain.attempts.events().stream().filter("end keyless#1 failed_over provider_credentials_missing"::equals)).hasSize(20);
    }

    @Test
    void aHalfOpenBreakerIsNotClosedByAProviderThatWasNeverCalled() {
        Chain chain = new Chain(keyless(), Provider.healthy("fallback"));
        chain.breakerOf("keyless").transitionToOpenState();
        chain.breakerOf("keyless").transitionToHalfOpenState();

        IntStream.range(0, 5).forEach(request -> chain.chat());

        assertThat(chain.breakerOf("keyless").getState()).isEqualTo(CircuitBreaker.State.HALF_OPEN);
    }

    @Test
    void aProviderPassedOverForMissingCredentialsIsNotCountedAsACallUpstream() {
        Chain chain = new Chain(keyless(), Provider.healthy("fallback"));

        assertThat(chain.chat()).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                completion -> assertThat(completion.upstreamAttempts()).isEqualTo(1));
        assertThat(chain.embed()).isInstanceOfSatisfying(EmbeddingOutcome.Success.class,
                success -> assertThat(success.upstreamAttempts()).isEqualTo(1));

        var streamed = chain.chatRouter().stream(new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), true),
                chain.attempts);
        JdkFlowAdapter.flowPublisherToFlux(streamed).blockLast(Duration.ofSeconds(5));
        assertThat(((com.aether.gateway.core.domain.AttributedStream) streamed).attribution().orElseThrow().upstreamAttempts())
                .isEqualTo(1);
    }

    @Test
    void whenNoProviderHasCredentialsNoCallUpstreamIsCounted() {
        assertThat(new Chain(keyless()).chat()).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                error -> assertThat(error.upstreamAttempts()).isZero());
    }
}
