package com.aether.gateway.observability;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.GenAiOperation;
import com.aether.gateway.core.domain.ProviderAttempt;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.test.simple.SimpleSpanBuilder;
import io.micrometer.tracing.test.simple.SimpleSpan;
import io.micrometer.tracing.test.simple.SimpleTracer;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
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

    private static final class SteppingClock extends Clock {
        private Instant now = NOW;

        void advanceMillis(long millis) {
            now = now.plusMillis(millis);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }

    private static Instant endFromSimpleSpanMicros(SimpleSpan span) {
        return Instant.ofEpochMilli(span.getEndTimestamp().toEpochMilli() / 1000);
    }

    private static final class ParentRecordingTracer extends SimpleTracer {
        private final List<TraceContext> parents = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public SimpleSpanBuilder spanBuilder() {
            return new SimpleSpanBuilder(this) {
                @Override
                public Span.Builder setParent(TraceContext context) {
                    parents.add(context);
                    return super.setParent(context);
                }
            };
        }
    }

    @Test
    void recordingAFinishedOperationNoLongerInventsAttemptSpansFromItsFailoverChain() {
        var f = fixture(false);

        f.telemetry().record(operation("OK", List.of("anthropic", "openai")));

        assertThat(f.tracer().getSpans()).extracting(SimpleSpan::getName).containsExactly("chat gpt-4o");
    }

    @Test
    void theSpanOfAnAttemptThatIsReportedLateEndsWhenTheAttemptDid() {
        var clock = new SteppingClock();
        var tracer = new SimpleTracer();
        var span = new MicrometerGenAiTelemetry(tracer, new SimpleMeterRegistry(), clock, false).start("chat", "gpt-4o");

        var attempt = span.started(new ProviderAttempt("openai", "m", 1));
        clock.advanceMillis(1);
        clock.advanceMillis(1500);
        attempt.endedEarlier(AttemptOutcome.failedOver("provider_error"), Duration.ofMillis(1500));

        assertThat(endFromSimpleSpanMicros(spanNamed(tracer, "attempt openai"))).isEqualTo(NOW.plusMillis(1));
        assertThat(spanNamed(tracer, "attempt openai").getTags()).containsEntry("error.type", "provider_error");
    }

    @Test
    void eachProviderAttemptIsAChildSpanTimedFromItsOwnStartToItsOwnEnd() {
        var clock = new SteppingClock();
        var tracer = new ParentRecordingTracer();
        var telemetry = new MicrometerGenAiTelemetry(tracer, new SimpleMeterRegistry(), clock, false);

        var request = telemetry.start("chat", "gpt-4o");
        clock.advanceMillis(5);
        var first = request.started(new ProviderAttempt("anthropic", "claude-haiku-5-5", 1));
        clock.advanceMillis(200);
        first.ended(AttemptOutcome.failedOver("rate_limited"));
        clock.advanceMillis(10);
        var second = request.started(new ProviderAttempt("openai", "gpt-4o", 2));
        clock.advanceMillis(300);
        second.ended(AttemptOutcome.served());
        request.end(operation("OK", List.of("anthropic", "openai")));

        var parent = spanNamed(tracer, "chat gpt-4o");
        var failed = spanNamed(tracer, "attempt anthropic");
        var served = spanNamed(tracer, "attempt openai");
        assertThat(parent.getStartTimestamp()).isEqualTo(NOW);
        assertThat(tracer.parents).containsExactly(parent.context(), parent.context());
        assertThat(failed.getParentId()).isEqualTo(parent.context().spanId());
        assertThat(served.getParentId()).isEqualTo(parent.context().spanId());
        assertThat(failed.getStartTimestamp()).isEqualTo(NOW.plusMillis(5));
        assertThat(endFromSimpleSpanMicros(failed)).isEqualTo(NOW.plusMillis(205));
        assertThat(endFromSimpleSpanMicros(failed)).isBefore(served.getStartTimestamp());
        assertThat(endFromSimpleSpanMicros(served)).isEqualTo(NOW.plusMillis(515));
        assertThat(failed.getTags())
                .containsEntry("aether.attempt.outcome", "failed_over")
                .containsEntry("error.type", "rate_limited")
                .containsEntry("aether.failover.attempt", "1")
                .containsEntry("aether.upstream.model", "claude-haiku-5-5");
        assertThat(served.getTags()).containsEntry("aether.attempt.outcome", "served").doesNotContainKey("error.type");
        assertThat(parent.getTags()).containsEntry("aether.failover.attempt_count", "2");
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

    @Test
    void anEmbeddingsOperationIsNamedAfterItsModelAndRecordsOnlyInputTokenUsage() {
        var f = fixture(false);
        var embeddings = new GenAiOperation("embeddings", "openai", "embed", "text-embedding-3-small", 12, 0, List.of(), null, null,
                BigDecimal.ZERO, "BYPASS", 1, List.of("openai"), "OK", 40, null, null);

        f.telemetry().record(embeddings);

        assertThat(spanNamed(f.tracer(), "embeddings embed").getTags()).containsEntry("gen_ai.operation.name", "embeddings");
        assertThat(f.registry().get("gen_ai.client.token.usage").tag("gen_ai.token.type", "input").summary().totalAmount()).isEqualTo(12);
        assertThat(f.registry().find("gen_ai.client.token.usage").tag("gen_ai.token.type", "output").summary()).isNull();
    }
}
