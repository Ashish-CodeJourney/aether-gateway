package com.aether.gateway.core.domain.experiment;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.port.ShadowRecordPort;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Sends a sampled share of a route's requests to its candidate route after the client has its answer.
 * The call runs on {@code executor}, never on the client's path; it is charged to the route's daily shadow budget,
 * never to the caller's key quota or customer budget, and its outcome is kept as a {@link ShadowRecord}.
 */
public final class ShadowMirror {

    /** Calls a route through the gateway's own routing and prices the result. Implementations may throw. */
    @FunctionalInterface
    public interface Caller {
        Call call(ChatCompletionRequest request);
    }

    public interface Metrics {
        void outcome(String route, String outcome);

        void cost(String route, BigDecimal costUsd);
    }

    public record Call(String status, String errorCode, int latencyMs, int inputTokens, int outputTokens, BigDecimal costUsd,
                       String output) {
        static Call failed(int latencyMs) {
            return new Call("ERROR", "shadow_call_failed", latencyMs, 0, 0, BigDecimal.ZERO, null);
        }
    }

    /** The primary request as it was dispatched (after PII redaction), and what the client got. */
    public record Primary(String route, String requestId, ChatCompletionRequest request, String apiKeyId, int latencyMs,
                          String output) {
    }

    private final ShadowRecordPort store;
    private final Caller caller;
    private final Executor executor;
    private final Clock clock;
    private final Metrics metrics;

    public ShadowMirror(ShadowRecordPort store, Caller caller, Executor executor, Clock clock, Metrics metrics) {
        this.store = store;
        this.caller = caller;
        this.executor = executor;
        this.clock = clock;
        this.metrics = metrics;
    }

    public void mirror(ShadowPolicy policy, Primary primary) {
        if (!policy.mirrors(primary.requestId())) {
            return;
        }
        try {
            executor.execute(() -> mirrorNow(policy, primary));
        } catch (RejectedExecutionException e) {
            metrics.outcome(primary.route(), "dropped");
        }
    }

    private void mirrorNow(ShadowPolicy policy, Primary primary) {
        try {
            Instant startOfDay = LocalDate.now(clock.withZone(ZoneOffset.UTC)).atStartOfDay(ZoneOffset.UTC).toInstant();
            if (!policy.withinBudget(store.spentSince(primary.route(), startOfDay))) {
                metrics.outcome(primary.route(), "skipped_budget");
                return;
            }
            Call candidate = call(nonStreaming(primary.request(), policy.candidateRoute()));
            Optional<Call> judged = policy.judgeRoute()
                    .filter(judge -> "OK".equals(candidate.status()) && primary.output() != null)
                    .map(judge -> call(ShadowJudge.question(judge, latestUserMessage(primary.request()), primary.output(), candidate.output())
                            .withAttribution(primary.request().attribution())));
            ShadowRecord record = new ShadowRecord(UUID.randomUUID(), primary.route(), policy.candidateRoute(), primary.apiKeyId(),
                    candidate.status(), candidate.errorCode(), primary.latencyMs(), candidate.latencyMs(),
                    candidate.inputTokens(), candidate.outputTokens(), candidate.costUsd(), primary.output(), candidate.output(),
                    judged.filter(j -> "OK".equals(j.status())).flatMap(j -> ShadowJudge.parseScore(j.output())).orElse(null),
                    judged.map(Call::costUsd).orElse(BigDecimal.ZERO), clock.instant());
            store.save(record);
            metrics.outcome(primary.route(), "OK".equals(candidate.status()) ? "ok" : "error");
            metrics.cost(primary.route(), record.totalCostUsd());
        } catch (RuntimeException e) {
            metrics.outcome(primary.route(), "error");
        }
    }

    private Call call(ChatCompletionRequest request) {
        long start = System.nanoTime();
        try {
            return caller.call(request);
        } catch (RuntimeException e) {
            return Call.failed((int) ((System.nanoTime() - start) / 1_000_000));
        }
    }

    private static ChatCompletionRequest nonStreaming(ChatCompletionRequest r, String route) {
        return new ChatCompletionRequest(route, r.messages(), false, r.temperature(), r.tools(), r.toolChoice(), r.thinking(),
                r.options().withStrict(false), r.responseFormat(), r.attribution());
    }

    private static String latestUserMessage(ChatCompletionRequest request) {
        return request.messages().reversed().stream()
                .filter(m -> "user".equals(m.role()) && m.content() != null)
                .map(ChatMessage::content)
                .findFirst()
                .orElse("");
    }
}
