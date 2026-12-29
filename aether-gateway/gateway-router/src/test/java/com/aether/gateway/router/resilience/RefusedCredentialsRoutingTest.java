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
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.credentials.BringYourOwnKeyProviderAdapter;
import com.aether.gateway.router.routing.BuiltByItsFirstCall;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A provider that refuses the gateway's credentials costs the request a
 * provider, not an answer; one that refuses the caller's own key, or
 * blocks the content, ends the request.
 */
class RefusedCredentialsRoutingTest {

    enum Call { CHAT, STREAM, EMBEDDINGS }

    private static final UpstreamFailure REFUSED = UpstreamFailure.httpStatus(401, "Incorrect API key provided: sk-secret");
    private static final UpstreamFailure FILTERED = UpstreamFailure.contentFiltered(Optional.of("violence"));

    /** Always fails the same way, or always answers. */
    private static class Provider implements ProviderAdapter {
        private final String name;
        private final Optional<UpstreamFailure> failure;
        private int calls;

        private Provider(String name, UpstreamFailure failure) {
            this.name = name;
            this.failure = Optional.ofNullable(failure);
        }

        private Optional<UpstreamFailure> next() {
            calls++;
            return failure;
        }

        @Override
        public String providerName() {
            return name;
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

    private record Result(String servedBy, ProviderResponse.ProviderError error) {
    }

    private static final class Gateway {
        private final List<String> outcomes = new ArrayList<>();
        private final List<String> refusals = new ArrayList<>();
        private final CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        private final ResilientRouter chat;
        private final ResilientEmbeddingRouter embeddings;

        private Gateway(ProviderAdapter... providers) {
            Map<String, ProviderAdapter> adapters = new LinkedHashMap<>();
            Arrays.stream(providers).forEach(provider -> adapters.put(provider.providerName(), provider));
            RouteConfig route = new RouteConfig("alias", adapters.keySet().stream().map(name -> new ChainMember(name, "m", null)).toList());
            RoutingSource policy = new RoutingSource() {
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
            RoutingSource routing = new CredentialWatch(policy, refusal -> refusals.add(refusal.provider() + " " + refusal.httpStatus()));
            RetryRules rules = new RetryRules(new RetryBackoff(0, 0), 2, Duration.ofSeconds(10));
            this.chat = new ResilientRouter(routing, breakers, BulkheadRegistry.ofDefaults(), rules, UpstreamTimeouts.DEFAULTS, null);
            this.embeddings = new ResilientEmbeddingRouter(routing, breakers, BulkheadRegistry.ofDefaults(), rules, UpstreamTimeouts.DEFAULTS, null);
        }

        Result call(Call call) {
            return callAs(null, call);
        }

        /** Calls the breaker has counted, whichever way. */
        int callsCountedFor(String provider) {
            return breakers.circuitBreaker(provider + ":m").getMetrics().getNumberOfBufferedCalls();
        }

        float failureRateOf(String provider) {
            return breakers.circuitBreaker(provider + ":m").getMetrics().getNumberOfFailedCalls();
        }

        Result callAs(String apiKeyId, Call call) {
            return switch (call) {
                case CHAT -> chat(apiKeyId);
                case STREAM -> stream(apiKeyId);
                case EMBEDDINGS -> embed(apiKeyId);
            };
        }

        private ChatCompletionRequest request(String apiKeyId, boolean stream) {
            ChatCompletionRequest request = new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), stream);
            return apiKeyId == null ? request : request.withAttribution(request.attribution().forApiKey(apiKeyId));
        }

        private Result chat(String apiKeyId) {
            return switch (chat.complete(request(apiKeyId, false), this::observe)) {
                case ProviderResponse.Completion completion -> new Result(completion.servedByProvider(), null);
                case ProviderResponse.ProviderError error -> new Result(null, error);
                case ProviderResponse.StreamChunk chunk -> throw new AssertionError(chunk);
            };
        }

        private Result stream(String apiKeyId) {
            var stream = (com.aether.gateway.core.domain.AttributedStream) chat.stream(request(apiKeyId, true), this::observe);
            try {
                JdkFlowAdapter.flowPublisherToFlux(stream).blockLast(Duration.ofSeconds(5));
                return new Result(stream.attribution().orElseThrow().servedByProvider(), null);
            } catch (ProviderStreamException failure) {
                var route = stream.attribution().orElseThrow();
                return new Result(null, new ProviderResponse.ProviderError(failure.errorCode(), failure.getMessage(), failure.httpStatus(),
                        failure.retryable(), 1, route.failoverChain(), route.upstreamAttempts(), failure.retryAfter()).withUsage(failure.usage()));
            }
        }

        private Result embed(String apiKeyId) {
            EmbeddingRequest request = new EmbeddingRequest("alias", List.of("hi"), null);
            return switch (embeddings.embed(apiKeyId == null ? request : request.forApiKey(apiKeyId), this::observe)) {
                case EmbeddingOutcome.Success success -> new Result(success.servedByProvider(), null);
                case EmbeddingOutcome.Failure failure -> new Result(null, failure.error());
            };
        }

        private com.aether.gateway.core.port.ProviderAttemptObserver.InFlightAttempt observe(
                com.aether.gateway.core.domain.ProviderAttempt attempt) {
            return outcome -> outcomes.add(attempt.provider() + " " + outcome.outcome()
                    + outcome.errorType().map(type -> " " + type).orElse("")
                    + outcome.retryAfter().map(wait -> " " + wait).orElse(""));
        }
    }

    private static ProviderAdapter withAKeyOfTheCallers(Provider gatewayHeld, Provider callerHeld) {
        return new BringYourOwnKeyProviderAdapter(gatewayHeld,
                (apiKeyId, provider) -> "team-a".equals(apiKeyId) ? Optional.of("team-a-key") : Optional.empty(),
                name -> Optional.of("sk-team-a"), key -> callerHeld);
    }

    @ParameterizedTest
    @EnumSource
    void theNextProviderServesARequestWhoseFirstProviderRefusedTheGatewaysKey(Call call) {
        Provider primary = new Provider("primary", REFUSED);
        Gateway gateway = new Gateway(primary, new Provider("fallback", null));

        assertThat(gateway.call(call).servedBy()).isEqualTo("fallback");
        assertThat(primary.calls).as("not asked again with the same key").isEqualTo(1);
        assertThat(gateway.failureRateOf("primary")).isEqualTo(1);
        assertThat(gateway.outcomes).containsExactly("primary failed_over provider_auth_failed", "fallback served");
    }

    @ParameterizedTest
    @EnumSource
    void whenTheLastProviderRefusedTheKeyTheCallerIsNotToldAboutIt(Call call) {
        ProviderResponse.ProviderError error = new Gateway(new Provider("primary", REFUSED)).call(call).error();

        assertThat(error.httpStatus()).isEqualTo(502);
        assertThat(error.errorCode()).isEqualTo("no_healthy_provider");
        assertThat(error.message()).doesNotContain("sk-secret", "Incorrect");
    }

    @ParameterizedTest
    @EnumSource
    void everyRefusalOfTheGatewaysKeyIsReportedToTheOperator(Call call) {
        Gateway gateway = new Gateway(new Provider("primary", REFUSED), new Provider("fallback", null));

        gateway.call(call);
        gateway.call(call);

        assertThat(gateway.refusals).containsExactly("primary 401", "primary 401");
    }

    @ParameterizedTest
    @EnumSource
    void aRefusedKeyOfTheCallersEndsTheRequestAndIsNotBilledToAnotherKey(Call call) {
        Provider gatewayHeld = new Provider("primary", null);
        Provider fallback = new Provider("fallback", null);
        Gateway gateway = new Gateway(withAKeyOfTheCallers(gatewayHeld, new Provider("primary", REFUSED)), fallback);

        ProviderResponse.ProviderError error = gateway.callAs("team-a", call).error();

        assertThat(error.httpStatus()).isEqualTo(401);
        assertThat(error.errorCode()).isEqualTo("provider_auth_failed");
        assertThat(gatewayHeld.calls + fallback.calls).isZero();
        assertThat(gateway.failureRateOf("primary")).as("another caller's requests are not affected").isZero();
        assertThat(gateway.refusals).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void aCallerWithoutAKeyOfItsOwnFailsOverLikeAnyOther(Call call) {
        Gateway gateway = new Gateway(withAKeyOfTheCallers(new Provider("primary", REFUSED), new Provider("primary", null)), new Provider("fallback", null));

        assertThat(gateway.callAs("team-b", call).servedBy()).isEqualTo("fallback");
    }

    @ParameterizedTest
    @EnumSource
    void otherFailuresUnderTheCallersKeyStillFailOver(Call call) {
        Gateway gateway = new Gateway(
                withAKeyOfTheCallers(new Provider("primary", null), new Provider("primary", UpstreamFailure.httpStatus(503, "down"))), new Provider("fallback", null));

        assertThat(gateway.callAs("team-a", call).servedBy()).isEqualTo("fallback");
    }

    @ParameterizedTest
    @EnumSource
    void contentAProviderBlockedIsNotTakenToAnotherAndNotHeldAgainstIt(Call call) {
        Provider fallback = new Provider("fallback", null);
        Gateway gateway = new Gateway(new Provider("primary", FILTERED), fallback);

        ProviderResponse.ProviderError error = gateway.call(call).error();

        assertThat(error.httpStatus()).isEqualTo(400);
        assertThat(error.errorCode()).isEqualTo("content_filtered");
        assertThat(error.message()).contains("violence");
        assertThat(fallback.calls).isZero();
        assertThat(gateway.failureRateOf("primary")).isZero();
    }

    /** One caller's request can be what a provider forbids, and must not take the provider away from the others. */
    @ParameterizedTest
    @EnumSource
    void aForbiddenCallFailsOverAndIsReportedButSaysNothingAboutTheProvidersHealth(Call call) {
        Provider primary = new Provider("primary", UpstreamFailure.httpStatus(403, "blocked"));
        Gateway gateway = new Gateway(primary, new Provider("fallback", null));

        for (int request = 0; request < 150; request++) {
            assertThat(gateway.call(call).servedBy()).isEqualTo("fallback");
        }

        assertThat(primary.calls).isEqualTo(150);
        assertThat(gateway.callsCountedFor("primary")).isZero();
        assertThat(gateway.refusals).hasSize(150).containsOnly("primary 403");
    }

    @Test
    void aForbiddenErrorInsideAStreamIsNotHeldAgainstTheProviderEither() {
        ProviderAdapter primary = new Provider("primary", null) {
            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                return JdkFlowAdapter.publisherToFlowPublisher(Flux.just(new ProviderResponse.StreamChunk("s", 0, "Hel", false))
                        .concatWith(Flux.error(UpstreamFailure.httpStatus(403, "blocked").asStreamException())));
            }
        };
        Gateway gateway = new Gateway(primary);

        gateway.call(Call.STREAM);

        assertThat(gateway.failureRateOf("primary")).isZero();
    }

    /** An adapter of the application's own may still attach a wait to its refusal. */
    @ParameterizedTest
    @EnumSource
    void aRefusedKeyIsNoReasonToWaitAndNotTheWaitTheClientIsTold(Call call) {
        UpstreamFailure refusedWithAWait = UpstreamFailure.httpStatus(403, "blocked").withRetryAfter(Optional.of(Duration.ofSeconds(1)));
        UpstreamFailure limited = UpstreamFailure.httpStatus(429, "slow down").withRetryAfter(Optional.of(Duration.ofSeconds(30)));
        Provider primary = new Provider("primary", refusedWithAWait);
        Gateway gateway = new Gateway(primary, new Provider("fallback", limited));

        assertThat(gateway.call(call).error().retryAfter()).hasValueSatisfying(
                wait -> assertThat(wait).isBetween(Duration.ofSeconds(20), Duration.ofSeconds(30)));
        gateway.call(call);
        assertThat(primary.calls).as("other requests still try it first").isEqualTo(2);
        assertThat(gateway.outcomes).filteredOn(outcome -> outcome.startsWith("primary"))
                .containsOnly("primary failed_over provider_auth_failed");
    }

    @Test
    void theLogNamesTheProvidersOwnCodeForTheRefusalWhenItHasOne() {
        assertThat(new CredentialWatch.Refusal("p", 403, Optional.of("permission_error")).message()).contains("(status 403, permission_error)");
        assertThat(new CredentialWatch.Refusal("p", 401, Optional.empty()).message()).contains("(status 401)");
    }

    @ParameterizedTest
    @EnumSource(names = {"CHAT", "STREAM"})
    void usageReportedWithBlockedContentReachesTheCaller(Call call) {
        Gateway gateway = new Gateway(new Provider("primary", FILTERED.withUsage(Optional.of(Usage.of(3, 4)))));

        assertThat(gateway.call(call).error().usage()).contains(Usage.of(3, 4));
    }

    static Stream<Method> optionalQuestionsToAnAdapter() {
        return Stream.concat(Stream.of(ProviderAdapter.class.getMethods()).filter(Method::isDefault),
                Stream.of(BuiltByItsFirstCall.class.getMethods()).filter(question -> Modifier.isAbstract(question.getModifiers())));
    }

    @ParameterizedTest
    @MethodSource("optionalQuestionsToAnAdapter")
    void theWatchedProviderAnswersEveryQuestionItself(Method question) throws ReflectiveOperationException {
        List<Method> asked = new ArrayList<>();
        ProviderAdapter adapter = (ProviderAdapter) Proxy.newProxyInstance(ProviderAdapter.class.getClassLoader(),
                new Class<?>[]{ProviderAdapter.class, BuiltByItsFirstCall.class},
                (proxy, method, arguments) -> {
                    asked.add(method);
                    return method.getReturnType() == boolean.class ? false : null;
                });
        RoutingSource routing = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.empty();
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String name) {
                return Optional.of(adapter);
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of();
            }
        };

        question.invoke(new CredentialWatch(routing, refusal -> { }).adapterFor("p").orElseThrow(), new Object[question.getParameterCount()]);

        assertThat(asked).containsExactly(question);
    }
}
