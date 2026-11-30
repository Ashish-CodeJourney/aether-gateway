package com.aether.gateway.observability;

import com.aether.gateway.core.domain.GenAiAttributes;
import com.aether.gateway.core.domain.GenAiOperation;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class MicrometerGenAiTelemetry implements GenAiTelemetryPort {

    private static final Logger log = LoggerFactory.getLogger(MicrometerGenAiTelemetry.class);
    private static final double[] TOKEN_BUCKETS = {1, 4, 16, 64, 256, 1024, 4096, 16384, 65536, 262144, 1048576, 4194304, 16777216, 67108864};
    private static final Duration[] DURATION_BUCKETS = {
            Duration.ofMillis(10), Duration.ofMillis(20), Duration.ofMillis(40), Duration.ofMillis(80), Duration.ofMillis(160),
            Duration.ofMillis(320), Duration.ofMillis(640), Duration.ofMillis(1280), Duration.ofMillis(2560), Duration.ofMillis(5120),
            Duration.ofMillis(10240), Duration.ofMillis(20480), Duration.ofMillis(40960), Duration.ofMillis(81920)};

    private final Tracer tracer;
    private final MeterRegistry registry;
    private final Clock clock;
    private final boolean captureContent;

    public MicrometerGenAiTelemetry(Tracer tracer, MeterRegistry registry, Clock clock, boolean captureContent) {
        this.tracer = tracer;
        this.registry = registry;
        this.clock = clock;
        this.captureContent = captureContent;
    }

    @Override
    public void record(GenAiOperation operation) {
        guarded("span", () -> emitSpans(operation));
        guarded("metrics", () -> recordMetrics(operation));
    }

    private void emitSpans(GenAiOperation operation) {
        Instant end = clock.instant();
        Instant start = end.minusMillis(operation.durationMs());
        Span parent = startSpan(tracer.spanBuilder(), operation.operationName() + " " + operation.requestModel(), start);
        applyAll(parent, GenAiAttributes.forOperation(operation, captureContent));
        if (!operation.succeeded()) {
            parent.tag("error.type", operation.status());
        }
        GenAiAttributes.forAttempts(operation).forEach(attributes -> {
            Span child = startSpan(tracer.spanBuilder().setParent(parent.context()),
                    "attempt " + attributes.get("gen_ai.provider.name"), start);
            applyAll(child, attributes);
            child.end(end.toEpochMilli(), TimeUnit.MILLISECONDS);
        });
        parent.end(end.toEpochMilli(), TimeUnit.MILLISECONDS);
    }

    private static Span startSpan(Span.Builder builder, String name, Instant start) {
        return builder.name(name).kind(Span.Kind.CLIENT).startTimestamp(start.toEpochMilli(), TimeUnit.MILLISECONDS).start();
    }

    @SuppressWarnings("unchecked")
    private static void applyAll(Span span, Map<String, Object> attributes) {
        attributes.forEach((key, value) -> {
            switch (value) {
                case Long l -> span.tag(key, l);
                case Double d -> span.tag(key, d);
                case List<?> list -> span.tagOfStrings(key, (List<String>) list);
                default -> span.tag(key, String.valueOf(value));
            }
        });
    }

    private void recordMetrics(GenAiOperation operation) {
        Tags base = Tags.of(
                "gen_ai.operation.name", operation.operationName(),
                "gen_ai.provider.name", orUnknown(operation.providerName()),
                "gen_ai.request.model", orUnknown(operation.requestModel()),
                "gen_ai.response.model", orUnknown(operation.responseModel()));
        Timer.builder("gen_ai.client.operation.duration")
                .tags(base.and("error.type", operation.succeeded() ? "none" : operation.status()))
                .serviceLevelObjectives(DURATION_BUCKETS)
                .register(registry)
                .record(operation.durationMs(), TimeUnit.MILLISECONDS);
        if (operation.providerName() == null) {
            return;
        }
        tokenUsage(base, "input").record(operation.inputTokens());
        tokenUsage(base, "output").record(operation.outputTokens());
    }

    private DistributionSummary tokenUsage(Tags base, String type) {
        return DistributionSummary.builder("gen_ai.client.token.usage")
                .baseUnit("{token}")
                .tags(base.and("gen_ai.token.type", type))
                .serviceLevelObjectives(TOKEN_BUCKETS)
                .register(registry);
    }

    private static String orUnknown(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }

    private static void guarded(String what, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            log.warn("GenAI telemetry {} emission failed; request unaffected", what, e);
        }
    }
}
