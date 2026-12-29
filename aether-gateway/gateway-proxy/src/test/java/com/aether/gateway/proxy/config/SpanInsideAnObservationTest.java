package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.context.CallerContext;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.micrometer.tracing.otel.bridge.OtelBaggageManager;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import org.junit.jupiter.api.Test;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An application with Micrometer Tracing on OpenTelemetry can make a span
 * of its own current inside an observation. The innermost one is the
 * caller's, and so the parent of the call to the provider: bringing the
 * observation back must not put the observation's own span over it.
 */
class SpanInsideAnObservationTest {

    private final Tracer tracer = SdkTracerProvider.builder().build().get("application");
    private final ObservationRegistry registry = observedWith(tracer);
    private final List<String> spansAtTheProvider = new CopyOnWriteArrayList<>();
    private final List<Observation> observationsAtTheProvider = new CopyOnWriteArrayList<>();

    private static ObservationRegistry observedWith(Tracer tracer) {
        OtelCurrentTraceContext current = new OtelCurrentTraceContext();
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(new DefaultTracingObservationHandler(
                new OtelTracer(tracer, current, event -> { }, new OtelBaggageManager(current, List.of(), List.of()))));
        return registry;
    }

    private static String currentSpan() {
        return Span.current().getSpanContext().getSpanId();
    }

    /** Runs this in an observation, with a span of the application's own current inside it. */
    private void inASpanInsideAnObservation(Runnable work) {
        Observation observation = Observation.start("request", registry);
        try (Observation.Scope outer = observation.openScope()) {
            Span inner = tracer.spanBuilder("inner").startSpan();
            assertThat(currentSpan()).as("the observation has a span").isNotEqualTo(Span.getInvalid().getSpanContext().getSpanId());
            try (Scope scope = inner.makeCurrent()) {
                work.run();
                assertThat(currentSpan()).as("the caller's thread is left as it was").isEqualTo(inner.getSpanContext().getSpanId());
            } finally {
                inner.end();
            }
        } finally {
            observation.stop();
        }
        assertThat(currentSpan()).isEqualTo(Span.getInvalid().getSpanContext().getSpanId());
    }

    private void look() {
        spansAtTheProvider.add(currentSpan());
        observationsAtTheProvider.add(registry.getCurrentObservation());
    }

    private ResilientRouter router() {
        ProviderAdapter provider = new ProviderAdapter() {
            @Override
            public String providerName() {
                return "p";
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                look();
                return UpstreamFailure.httpStatus(503, "down").asProviderError();
            }

            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                return JdkFlowAdapter.publisherToFlowPublisher(Flux.defer(() -> {
                    look();
                    return Flux.<ProviderResponse.StreamChunk>error(UpstreamFailure.httpStatus(503, "down").asStreamException());
                }));
            }
        };
        RouteConfig route = new RouteConfig("chat", List.of(new ChainMember("p", "m", null)));
        RoutingSource routing = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.of(route);
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Optional.of(provider);
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of("chat", route);
            }
        };
        return new ResilientRouter(routing, CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(), new RetryBackoff(1, 2), 1,
                UpstreamTimeouts.DEFAULTS, null);
    }

    private void assertTheProviderSawTheInnerSpanTwice(Runnable call) {
        StringBuilder inner = new StringBuilder();
        inASpanInsideAnObservation(() -> {
            inner.append(currentSpan());
            call.run();
        });

        assertThat(spansAtTheProvider).as("the first try and the second").containsExactly(inner.toString(), inner.toString());
        assertThat(observationsAtTheProvider).doesNotContainNull();
    }

    @Test
    void isTheParentOfACallThatIsNotStreamed() {
        assertTheProviderSawTheInnerSpanTwice(() -> router().complete(ChatCompletionRequest.builder("chat").user("hi").build()));
    }

    @Test
    void isTheParentOfAStreamOnItsFirstTryAndAfterAWait() {
        assertTheProviderSawTheInnerSpanTwice(() -> JdkFlowAdapter.flowPublisherToFlux(
                        router().stream(ChatCompletionRequest.builder("chat").user("hi").streamed().build()))
                .onErrorResume(failed -> Flux.empty()).blockLast(Duration.ofSeconds(20)));
    }

    @Test
    void isBroughtBackOnTheSameThreadAndOnAnother() {
        inASpanInsideAnObservation(() -> {
            String inner = currentSpan();
            CallerContext caller = CallerContext.capture();

            assertThat(caller.get(SpanInsideAnObservationTest::currentSpan)).as("same thread").isEqualTo(inner);
            assertThat(onAnotherThread(() -> caller.get(SpanInsideAnObservationTest::currentSpan) + " then " + currentSpan()))
                    .as("another thread, which keeps nothing").isEqualTo(inner + " then " + Span.getInvalid().getSpanContext().getSpanId());
        });
    }

    private static <T> T onAnotherThread(Supplier<T> work) {
        CompletableFuture<T> result = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                result.complete(work.get());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        return result.orTimeout(10, TimeUnit.SECONDS).join();
    }
}
