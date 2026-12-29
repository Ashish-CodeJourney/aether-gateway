package com.aether.gateway.observability.context;

import com.aether.gateway.core.domain.context.CallerContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/** The two places a tracing library keeps its current span in are both carried to the thread of an upstream call. */
class TraceContextCarriersTest {

    private static final ContextKey<String> TRACE = ContextKey.named("trace");

    private static <T> T onAnotherThread(Supplier<T> work) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                result.complete(work.get());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        return result.get(10, TimeUnit.SECONDS);
    }

    @Test
    void theCurrentMicrometerObservationIsCurrentOnTheOtherThread() throws Exception {
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(context -> true);
        Observation request = Observation.start("request", registry);
        CallerContext caller;
        try (Observation.Scope scope = request.openScope()) {
            caller = CallerContext.capture();
        }

        assertThat(onAnotherThread(() -> caller.get(registry::getCurrentObservation))).isSameAs(request);
        assertThat(onAnotherThread(() -> {
            caller.get(registry::getCurrentObservation);
            return registry.getCurrentObservationScope() == null;
        })).as("nothing is left behind on the thread").isTrue();
        request.stop();
    }

    @Test
    void theCurrentOpenTelemetryContextIsCurrentOnTheOtherThread() throws Exception {
        CallerContext caller;
        try (Scope scope = Context.current().with(TRACE, "request-1").makeCurrent()) {
            caller = CallerContext.capture();
        }

        assertThat(onAnotherThread(() -> caller.get(() -> Context.current().get(TRACE)))).isEqualTo("request-1");
        assertThat(onAnotherThread(() -> {
            caller.get(() -> Context.current().get(TRACE));
            return Context.current() == Context.root();
        })).as("nothing is left behind on the thread").isTrue();
    }
}
