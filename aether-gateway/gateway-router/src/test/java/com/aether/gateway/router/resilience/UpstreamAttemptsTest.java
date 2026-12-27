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
import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code upstreamAttempts} is every call made to a provider for one
 * request, retries and failovers included, on all three use cases. The
 * older {@code attemptCount} keeps the number it always had.
 */
@SuppressWarnings("deprecation")
class UpstreamAttemptsTest {

    private static final int ONE_RETRY_PER_PROVIDER = 1;
    private static final IntPredicate ALWAYS = call -> true;
    private static final IntPredicate NEVER = call -> false;

    /** A provider that fails the calls {@code failing} selects (counted from 1) with a 503, and serves the others. */
    private record Provider(String name, IntPredicate failing, AtomicInteger calls) implements ProviderAdapter {

        Provider(String name, IntPredicate failing) {
            this(name, failing, new AtomicInteger());
        }

        private <T> T nextCall(IntFunction<T> outcome) {
            return outcome.apply(calls.incrementAndGet());
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return nextCall(call -> failing.test(call)
                    ? new ProviderResponse.ProviderError("service_unavailable", "down", 503, true)
                    : new ProviderResponse.Completion(new ChatCompletionResponse("id", "chat.completion", 1L, request.model(),
                            List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "from " + name), "stop")), Usage.of(1, 1))));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return nextCall(call -> JdkFlowAdapter.publisherToFlowPublisher(failing.test(call)
                    ? Flux.<ProviderResponse.StreamChunk>error(new ProviderStreamException(503, "service_unavailable", "down", true))
                    : Flux.just(new ProviderResponse.StreamChunk("s", 0, "from " + name, true))));
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            return nextCall(call -> failing.test(call)
                    ? new EmbeddingOutcome.Failure(new ProviderResponse.ProviderError("service_unavailable", "down", 503, true))
                    : new EmbeddingOutcome.Success(new EmbeddingResponse(request.model(), List.of(new Embedding(0, List.of(0.1f))), 1)));
        }
    }

    private record Gateway(ResilientRouter chat, ResilientEmbeddingRouter embeddings, CircuitBreakerRegistry breakers) {
    }

    private static Gateway gatewayOn(Provider... providersInFailoverOrder) {
        RouteConfig route = new RouteConfig("smart",
                List.of(providersInFailoverOrder).stream().map(provider -> new ChainMember(provider.name(), "m", null)).toList());
        RoutingSource routing = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return alias.equals(route.alias()) ? Optional.of(route) : Optional.empty();
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return List.of(providersInFailoverOrder).stream()
                        .filter(provider -> provider.name().equals(providerName))
                        .map(ProviderAdapter.class::cast)
                        .findFirst();
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of(route.alias(), route);
            }
        };
        CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        BulkheadRegistry bulkheads = BulkheadRegistry.ofDefaults();
        RetryBackoff noWaiting = new RetryBackoff(0, 0);
        return new Gateway(
                new ResilientRouter(routing, breakers, bulkheads, noWaiting, ONE_RETRY_PER_PROVIDER, Duration.ofSeconds(5), null),
                new ResilientEmbeddingRouter(routing, breakers, bulkheads, noWaiting, ONE_RETRY_PER_PROVIDER, Duration.ofSeconds(5), null),
                breakers);
    }

    private static ChatCompletionRequest chat(String model) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hi")), false);
    }

    private static ProviderResponse.Completion completion(ProviderResponse response) {
        assertThat(response).isInstanceOf(ProviderResponse.Completion.class);
        return (ProviderResponse.Completion) response;
    }

    private static ProviderResponse.ProviderError error(ProviderResponse response) {
        assertThat(response).isInstanceOf(ProviderResponse.ProviderError.class);
        return (ProviderResponse.ProviderError) response;
    }

    private static StreamAttribution attributionAfterReading(Flow.Publisher<ProviderResponse.StreamChunk> stream) {
        Flux.from(JdkFlowAdapter.flowPublisherToFlux(stream)).onErrorResume(failure -> Flux.empty()).collectList().block(Duration.ofSeconds(5));
        return ((AttributedStream) stream).attribution().orElseThrow();
    }

    private static ProviderAttemptObserver recordingInto(List<ProviderAttempt> attempts) {
        return attempt -> {
            attempts.add(attempt);
            return outcome -> {
            };
        };
    }

    @Test
    void aCallRetriedOnThePrimaryAndServedByTheFallbackCountsThreeUpstreamAttempts() {
        Gateway gateway = gatewayOn(new Provider("primary", ALWAYS), new Provider("fallback", NEVER));
        List<ProviderAttempt> observed = new CopyOnWriteArrayList<>();

        ProviderResponse.Completion served = completion(gateway.chat().complete(chat("smart"), recordingInto(observed)));

        assertThat(served.servedByProvider()).isEqualTo("fallback");
        assertThat(served.failoverChain()).containsExactly("primary", "fallback");
        assertThat(served.upstreamAttempts()).isEqualTo(3);
        assertThat(observed).extracting(ProviderAttempt::number).containsExactly(1, 2, 3);
        assertThat(served.attemptCount()).as("the older number: tries on the provider that answered").isEqualTo(1);
    }

    @Test
    void aCallServedOnARetryCountsBothTries() {
        Gateway gateway = gatewayOn(new Provider("primary", call -> call == 1), new Provider("fallback", NEVER));

        ProviderResponse.Completion served = completion(gateway.chat().complete(chat("smart")));

        assertThat(served.servedByProvider()).isEqualTo("primary");
        assertThat(served.upstreamAttempts()).isEqualTo(2);
        assertThat(served.attemptCount()).isEqualTo(2);
    }

    @Test
    void aProviderSkippedBecauseItsCircuitIsOpenIsNotAnUpstreamAttempt() {
        Provider primary = new Provider("primary", NEVER);
        Gateway gateway = gatewayOn(primary, new Provider("fallback", NEVER));
        gateway.breakers().circuitBreaker("primary:m").transitionToForcedOpenState();

        ProviderResponse.Completion served = completion(gateway.chat().complete(chat("smart")));

        assertThat(served.servedByProvider()).isEqualTo("fallback");
        assertThat(served.failoverChain()).containsExactly("primary", "fallback");
        assertThat(primary.calls()).hasValue(0);
        assertThat(served.upstreamAttempts()).isEqualTo(1);
    }

    @Test
    void aCallThatEveryProviderFailedCountsEveryTry() {
        Gateway gateway = gatewayOn(new Provider("primary", ALWAYS), new Provider("fallback", ALWAYS));

        ProviderResponse.ProviderError failed = error(gateway.chat().complete(chat("smart")));

        assertThat(failed.errorCode()).isEqualTo("no_healthy_provider");
        assertThat(failed.upstreamAttempts()).isEqualTo(4);
        assertThat(failed.attemptCount()).as("the older number: providers tried").isEqualTo(2);
    }

    @Test
    void aCallToAnUnknownRouteMadeNoUpstreamAttempt() {
        Gateway gateway = gatewayOn(new Provider("primary", NEVER));

        assertThat(error(gateway.chat().complete(chat("no-such-route"))).upstreamAttempts()).isZero();
        assertThat(attributionAfterReading(gateway.chat().stream(chat("no-such-route"))).upstreamAttempts()).isZero();
    }

    @Test
    void aStreamRetriedOnThePrimaryAndServedByTheFallbackCountsThreeUpstreamAttempts() {
        Gateway gateway = gatewayOn(new Provider("primary", ALWAYS), new Provider("fallback", NEVER));
        List<ProviderAttempt> observed = new CopyOnWriteArrayList<>();

        StreamAttribution attribution = attributionAfterReading(gateway.chat().stream(chat("smart"), recordingInto(observed)));

        assertThat(attribution.servedByProvider()).isEqualTo("fallback");
        assertThat(attribution.failoverChain()).containsExactly("primary", "fallback");
        assertThat(attribution.upstreamAttempts()).isEqualTo(3);
        assertThat(observed).extracting(ProviderAttempt::number).containsExactly(1, 2, 3);
        assertThat(attribution.attemptCount()).as("the older number: tries on the provider that answered").isEqualTo(1);
    }

    @Test
    void aStreamThatSkipsAProviderWhoseCircuitIsOpenDoesNotCountIt() {
        Provider primary = new Provider("primary", NEVER);
        Gateway gateway = gatewayOn(primary, new Provider("fallback", NEVER));
        gateway.breakers().circuitBreaker("primary:m").transitionToForcedOpenState();

        StreamAttribution attribution = attributionAfterReading(gateway.chat().stream(chat("smart")));

        assertThat(attribution.servedByProvider()).isEqualTo("fallback");
        assertThat(primary.calls()).hasValue(0);
        assertThat(attribution.upstreamAttempts()).isEqualTo(1);
    }

    @Test
    void aStreamThatEveryProviderFailedCountsEveryTry() {
        Gateway gateway = gatewayOn(new Provider("primary", ALWAYS), new Provider("fallback", ALWAYS));

        StreamAttribution attribution = attributionAfterReading(gateway.chat().stream(chat("smart")));

        assertThat(attribution.servedByProvider()).isNull();
        assertThat(attribution.upstreamAttempts()).isEqualTo(4);
    }

    @Test
    void embeddingsRetriedOnThePrimaryAndServedByTheFallbackCountThreeUpstreamAttempts() {
        Gateway gateway = gatewayOn(new Provider("primary", ALWAYS), new Provider("fallback", NEVER));

        EmbeddingOutcome outcome = gateway.embeddings().embed(new EmbeddingRequest("smart", List.of("hi"), null));

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Success.class, served -> {
            assertThat(served.servedByProvider()).isEqualTo("fallback");
            assertThat(served.upstreamAttempts()).isEqualTo(3);
            assertThat(served.attemptCount()).as("for embeddings the older number was already every provider call").isEqualTo(3);
        });
    }

    @Test
    void embeddingsThatEveryProviderFailedCountEveryTry() {
        Gateway gateway = gatewayOn(new Provider("primary", ALWAYS), new Provider("fallback", ALWAYS));

        EmbeddingOutcome outcome = gateway.embeddings().embed(new EmbeddingRequest("smart", List.of("hi"), null));

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class,
                failed -> assertThat(failed.error().upstreamAttempts()).isEqualTo(4));
    }

    @Test
    void aResponseStraightFromAnAdapterIsOneUpstreamAttempt() {
        Provider provider = new Provider("primary", NEVER);

        assertThat(completion(provider.invoke(chat("m"))).upstreamAttempts()).isEqualTo(1);
        assertThat(new ProviderResponse.ProviderError("rate_limited", "slow down", 429, true).upstreamAttempts()).isEqualTo(1);
        assertThat(provider.embed(new EmbeddingRequest("m", List.of("hi"), null)))
                .isInstanceOfSatisfying(EmbeddingOutcome.Success.class, served -> assertThat(served.upstreamAttempts()).isEqualTo(1));
    }
}
