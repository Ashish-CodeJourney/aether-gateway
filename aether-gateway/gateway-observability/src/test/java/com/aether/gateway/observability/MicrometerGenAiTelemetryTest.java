package com.aether.gateway.observability;

import com.aether.gateway.core.domain.GenAiOperation;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.test.simple.SimpleSpan;
import io.micrometer.tracing.test.simple.SimpleTracer;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerGenAiTelemetryTest {

    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");

    private record Fixture(SimpleTracer tracer, SimpleMeterRegistry registry, MicrometerGenAiTelemetry telemetry) {
    }

    private static Fixture fixture(boolean captureContent) {
        var tracer = new SimpleTracer();
        var registry = new SimpleMeterRegistry();
        var telemetry = new MicrometerGenAiTelemetry(tracer, registry, Clock.fixed(NOW, ZoneOffset.UTC), captureContent);
        return new Fixture(tracer, registry, telemetry);
    }

    private static GenAiOperation operation(String status, List<String> chain) {
        return new GenAiOperation(
                "chat", "openai", "gpt-4o", "gpt-4o-mini",
                100, 40, List.of("stop"), 0.2, null,
                new BigDecimal("0.5"), "MISS", chain.size(), chain, status, 1500, "prompt", "answer");
    }

    private static SimpleSpan spanNamed(SimpleTracer tracer, String name) {
        return tracer.getSpans().stream().filter(s -> s.getName().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void emitsAClientSpanNamedAfterOperationAndModelBackdatedByItsDuration() {
        var f = fixture(false);

        f.telemetry().record(operation("OK", List.of("openai")));

        var span = spanNamed(f.tracer(), "chat gpt-4o");
        assertThat(span.getKind()).isEqualTo(Span.Kind.CLIENT);
        assertThat(span.getStartTimestamp()).isEqualTo(NOW.minusMillis(1500));
        assertThat(span.getTags())
                .containsEntry("gen_ai.request.model", "gpt-4o")
                .containsEntry("gen_ai.usage.input_tokens", "100")
                .containsEntry("aether.cost_usd", "0.5")
                .doesNotContainKey("gen_ai.input.messages");
    }

    @Test
    void capturesContentOnlyWhenOptedIn() {
        var f = fixture(true);

        f.telemetry().record(operation("OK", List.of("openai")));

        assertThat(spanNamed(f.tracer(), "chat gpt-4o").getTags()).containsEntry("gen_ai.input.messages", "prompt");
    }

    @Test
    void emitsOneChildSpanPerProviderAttemptUnderTheOperationSpan() {
        var f = fixture(false);

        f.telemetry().record(operation("OK", List.of("anthropic", "openai")));

        var parent = spanNamed(f.tracer(), "chat gpt-4o");
        var attempts = f.tracer().getSpans().stream().filter(s -> s.getName().startsWith("attempt ")).toList();
        assertThat(attempts).extracting(SimpleSpan::getName).containsExactlyInAnyOrder("attempt anthropic", "attempt openai");
        assertThat(attempts).allSatisfy(a -> assertThat(a.getParentId()).isEqualTo(parent.context().spanId()));
        assertThat(spanNamed(f.tracer(), "attempt anthropic").getTags()).containsEntry("aether.failover.attempt", "1");
    }

    @Test
    void marksTheOperationSpanAsErroredWhenTheRequestDidNotSucceed() {
        var f = fixture(false);

        f.telemetry().record(operation("FAILED", List.of("openai")));

        assertThat(spanNamed(f.tracer(), "chat gpt-4o").getTags()).containsEntry("error.type", "FAILED");
    }

    @Test
    void recordsTheGenAiClientTokenUsageHistogramPerTokenType() {
        var f = fixture(false);

        f.telemetry().record(operation("OK", List.of("openai")));

        DistributionSummary input = f.registry().get("gen_ai.client.token.usage")
                .tag("gen_ai.token.type", "input").tag("gen_ai.provider.name", "openai")
                .tag("gen_ai.request.model", "gpt-4o").tag("gen_ai.response.model", "gpt-4o-mini")
                .tag("gen_ai.operation.name", "chat").summary();
        DistributionSummary output = f.registry().get("gen_ai.client.token.usage").tag("gen_ai.token.type", "output").summary();
        assertThat(input.totalAmount()).isEqualTo(100);
        assertThat(output.totalAmount()).isEqualTo(40);
    }

    @Test
    void recordsTheGenAiClientOperationDurationHistogram() {
        var f = fixture(false);

        f.telemetry().record(operation("FAILED", List.of("openai")));

        Timer duration = f.registry().get("gen_ai.client.operation.duration").tag("error.type", "FAILED").timer();
        assertThat(duration.totalTime(TimeUnit.MILLISECONDS)).isEqualTo(1500);
    }

    @Test
    void skipsTokenUsageForRequestsThatNeverReachedAProvider() {
        var f = fixture(false);
        var rejected = new GenAiOperation("chat", null, "gpt-4o", null, 0, 0, List.of(), null, null,
                BigDecimal.ZERO, "BYPASS", 0, List.of(), "UNAUTHENTICATED", 2, null, null);

        f.telemetry().record(rejected);

        assertThat(f.registry().find("gen_ai.client.token.usage").summaries()).isEmpty();
        assertThat(f.registry().get("gen_ai.client.operation.duration").tag("gen_ai.provider.name", "unknown").timer().count()).isEqualTo(1);
    }

    @Test
    void aTracingFailureNeitherThrowsIntoTheRequestPathNorSuppressesMetrics() {
        var registry = new SimpleMeterRegistry();
        var telemetry = new MicrometerGenAiTelemetry(null, registry, Clock.fixed(NOW, ZoneOffset.UTC), false);

        telemetry.record(operation("OK", List.of("openai")));

        assertThat(registry.find("gen_ai.client.operation.duration").timers()).hasSize(1);
    }
}
