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
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.aether.gateway.core.domain.RequestParameter.FREQUENCY_PENALTY;
import static com.aether.gateway.core.domain.RequestParameter.LOGIT_BIAS;
import static com.aether.gateway.core.domain.RequestParameter.SEED;
import static com.aether.gateway.core.domain.RequestParameter.TOP_K;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * A parameter the provider has no equivalent for is reported on the
 * attempt and on the answer, and with strict parameters a provider that
 * would ignore one is passed over instead.
 */
class IgnoredParametersRoutingTest {

    private static final GenerationOptions TUNED = GenerationOptions.NONE.withFrequencyPenalty(0.5).withSeed(7L);

    /** Supports everything but {@code unsupported}; fails every call when {@code down}. */
    private record Provider(String name, Set<RequestParameter> unsupported, Set<RequestParameter> lowered, boolean down, List<String> modelsCalled) implements ProviderAdapter {

        static Provider without(String name, RequestParameter... unsupported) {
            return new Provider(name, Set.of(unsupported), Set.of(), false, new CopyOnWriteArrayList<>());
        }

        Provider thatIsDown() {
            return new Provider(name, unsupported, lowered, true, modelsCalled);
        }

        Provider lowering(RequestParameter... parameters) {
            return new Provider(name, unsupported, Set.of(parameters), down, modelsCalled);
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            assertThat(request.model()).isEqualTo("m");
            return RequestParameter.askedForBy(request).stream()
                    .filter(asked -> unsupported.contains(asked) || request.options().strict() && lowered.contains(asked)).collect(Collectors.toSet());
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            modelsCalled.add(request.model());
            return down
                    ? new ProviderResponse.ProviderError("service_unavailable", "down", 503, true)
                    : new ProviderResponse.Completion(new ChatCompletionResponse("id", "chat.completion", 1L, request.model(),
                            List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "ok"), "stop")), Usage.of(1, 1)));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            modelsCalled.add(request.model());
            return JdkFlowAdapter.publisherToFlowPublisher(down
                    ? Flux.error(new ProviderStreamException(503, "service_unavailable", "down", true))
                    : Flux.just(new ProviderResponse.StreamChunk("s", 0, "ok", true, List.of(), "stop", Usage.of(1, 1))));
        }
    }

    private static ResilientRouter routerOver(ProviderAdapter... chain) {
        RouteConfig route = new RouteConfig("smart", Stream.of(chain).map(p -> new ChainMember(p.providerName(), "m", null)).toList());
        RoutingSource routing = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.of(route);
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Stream.of(chain).filter(p -> p.providerName().equals(providerName)).findFirst();
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of("smart", route);
            }
        };
        return new ResilientRouter(routing, CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(), new RetryBackoff(0, 0), 0,
                Duration.ofSeconds(5), null);
    }

    private static ChatCompletionRequest request(GenerationOptions options) {
        return new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "hi")), false, null, null, null, null, options);
    }

    private static ProviderAttemptObserver recordingInto(List<ProviderAttempt> attempts) {
        return attempt -> {
            attempts.add(attempt);
            return outcome -> {
            };
        };
    }

    private record Read(StreamAttribution attribution, Throwable failure) {
    }

    private static Read read(Flow.Publisher<ProviderResponse.StreamChunk> stream) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        JdkFlowAdapter.flowPublisherToFlux(stream).doOnError(failure::set).onErrorResume(e -> Flux.empty()).blockLast(Duration.ofSeconds(5));
        return new Read(((AttributedStream) stream).attribution().orElseThrow(), failure.get());
    }

    @Test
    void anAnswerNamesTheParametersItsProviderIgnored() {
        var completion = (ProviderResponse.Completion) routerOver(Provider.without("a", FREQUENCY_PENALTY, TOP_K)).complete(request(TUNED));

        assertThat(completion.ignoredParameters()).containsExactly(FREQUENCY_PENALTY);
    }

    @Test
    void anAnswerSaysWhatItTakesToPriceItAndWhatWasIgnored() {
        ResilientRouter router = routerOver(Provider.without("a", FREQUENCY_PENALTY));

        var completion = (ProviderResponse.Completion) router.complete(request(TUNED));
        StreamAttribution stream = read(router.stream(request(TUNED))).attribution();

        assertThat(completion.servedModel()).isEqualTo("m");
        assertThat(completion.ignoredParameters()).containsExactly(FREQUENCY_PENALTY);
        assertThat(stream.servedModel()).isEqualTo("m");
        assertThat(stream.usage()).contains(Usage.of(1, 1));
        assertThat(stream.ignoredParameters()).containsExactly(FREQUENCY_PENALTY);
    }

    @Test
    void aRequestThatAsksForNothingUnsupportedReportsNothing() {
        var completion = (ProviderResponse.Completion) routerOver(Provider.without("a", LOGIT_BIAS)).complete(request(TUNED));

        assertThat(completion.ignoredParameters()).isEmpty();
    }

    @Test
    void afterAFailoverOnlyTheProviderThatAnsweredCountsAndEachAttemptNamesItsOwn() {
        List<ProviderAttempt> attempts = new CopyOnWriteArrayList<>();
        ResilientRouter router = routerOver(Provider.without("a", FREQUENCY_PENALTY).thatIsDown(), Provider.without("b", SEED));

        var completion = (ProviderResponse.Completion) router.complete(request(TUNED), recordingInto(attempts));

        assertThat(completion.ignoredParameters()).containsExactly(SEED);
        assertThat(attempts).extracting(ProviderAttempt::ignoredParameters).containsExactly(Set.of(FREQUENCY_PENALTY), Set.of(SEED));
    }

    @Test
    void aStreamReportsThemOnItsAttributionAndItsAttempts() {
        List<ProviderAttempt> attempts = new CopyOnWriteArrayList<>();
        ResilientRouter router = routerOver(Provider.without("a", FREQUENCY_PENALTY).thatIsDown(), Provider.without("b", SEED));

        Read read = read(router.stream(request(TUNED), recordingInto(attempts)));

        assertThat(read.attribution().ignoredParameters()).containsExactly(SEED);
        assertThat(attempts).extracting(ProviderAttempt::ignoredParameters).containsExactly(Set.of(FREQUENCY_PENALTY), Set.of(SEED));
    }

    @Test
    void withStrictParametersAProviderThatWouldIgnoreOneIsPassedOver() {
        Provider lacking = Provider.without("a", FREQUENCY_PENALTY);
        Provider supporting = Provider.without("b");

        var completion = (ProviderResponse.Completion) routerOver(lacking, supporting).complete(request(TUNED.withStrict(true)));
        Read read = read(routerOver(lacking, supporting).stream(request(TUNED.withStrict(true))));

        assertThat(completion.servedByProvider()).isEqualTo("b");
        assertThat(completion.failoverChain()).containsExactly("b");
        assertThat(read.attribution().servedByProvider()).isEqualTo("b");
        assertThat(lacking.modelsCalled()).isEmpty();
    }

    @Test
    void theDebugLogNamesAParameterTheProviderIsOnlySentAChangedValueFor() {
        List<String> lines = new CopyOnWriteArrayList<>();
        Logger logger = Logger.getLogger(ParameterSupport.class.getName());
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                lines.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        handler.setLevel(Level.ALL);
        logger.addHandler(handler);
        logger.setLevel(Level.ALL);
        try {
            routerOver(Provider.without("a", FREQUENCY_PENALTY).lowering(SEED)).complete(request(TUNED));

            assertThat(lines).anySatisfy(line -> assertThat(line).contains("a has no equivalent for frequency_penalty"))
                    .anySatisfy(line -> assertThat(line).contains("a is sent a changed value for seed"));
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(null);
        }
    }

    @Test
    void withStrictParametersAndNoProviderThatSupportsThemAllTheRequestIsRefusedNamingBoth() {
        Provider a = Provider.without("a", FREQUENCY_PENALTY, SEED);
        Provider b = Provider.without("b", SEED);

        var error = (ProviderResponse.ProviderError) routerOver(a, b).complete(request(TUNED.withStrict(true)));
        Read read = read(routerOver(a, b).stream(request(TUNED.withStrict(true))));

        assertThat(error.errorCode()).isEqualTo("unsupported_parameter");
        assertThat(error.httpStatus()).isEqualTo(400);
        assertThat(error.retryable()).isFalse();
        assertThat(error.upstreamAttempts()).isZero();
        assertThat(error.message()).contains("supports every parameter of the request as asked").contains("a: seed, frequency_penalty").contains("b: seed");
        assertThat(read.failure()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.errorCode()).isEqualTo("unsupported_parameter");
            assertThat(failure.httpStatus()).isEqualTo(400);
            assertThat(failure.getMessage()).isEqualTo(error.message());
        });
        assertThat(a.modelsCalled()).isEmpty();
        assertThat(b.modelsCalled()).isEmpty();
    }

    @Test
    void anAdapterThatCannotSayWhatItIgnoresIsCalledAllTheSame() {
        Provider provider = Provider.without("a");
        ProviderAdapter unsure = new ProviderAdapter() {
            @Override
            public String providerName() {
                return "a";
            }

            @Override
            public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
                throw new IllegalStateException("not now");
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                return provider.invoke(request);
            }

            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                return provider.invokeStreaming(request);
            }
        };

        assertThat(routerOver(unsure).complete(request(TUNED))).isInstanceOf(ProviderResponse.Completion.class);
    }

    @Test
    void anAdapterWrittenBeforeThePenaltiesExistedReportsThemAsIgnored() {
        ProviderAdapter older = new ProviderAdapter() {
            @Override
            public String providerName() {
                return "older";
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                return null;
            }

            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                return null;
            }
        };

        assertThat(older.ignoredParameters(request(TUNED.withLogitBias(Map.of("1", 1))))).containsExactlyInAnyOrder(FREQUENCY_PENALTY, LOGIT_BIAS);
    }
}
