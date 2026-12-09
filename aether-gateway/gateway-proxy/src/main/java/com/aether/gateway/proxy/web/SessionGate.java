package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.RunLimits;
import com.aether.gateway.core.domain.SessionAdmission;
import com.aether.gateway.core.domain.SessionId;
import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.domain.SessionRejection;
import com.aether.gateway.core.domain.SessionTotals;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolLoopDetector;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.SessionGuardPort;
import com.aether.gateway.core.port.SessionLimitsPort;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;

public class SessionGate {

    public sealed interface Check {

        default Optional<SessionId> sessionIdIfAny() {
            return switch (this) {
                case NoSession ignored -> Optional.empty();
                case Untracked untracked -> Optional.of(untracked.sessionId());
                case Tracked tracked -> Optional.of(tracked.sessionId());
                case Rejected rejected -> Optional.of(rejected.sessionId());
            };
        }

        record NoSession() implements Check {
        }

        record Untracked(SessionId sessionId) implements Check {
        }

        record Tracked(String keyId, SessionId sessionId, SessionTotals totals, RunLimits run) implements Check {

            public Tracked(String keyId, SessionId sessionId, SessionTotals totals) {
                this(keyId, sessionId, totals, RunLimits.NONE);
            }
        }

        record Rejected(SessionId sessionId, SessionRejection reason) implements Check {
        }
    }

    private final SessionGuardPort guard;
    private final SessionLimitsPort limits;
    private final UnaryOperator<String> canonicalizeArguments;
    private final MetricsPort metrics;
    private final int defaultToolLoopThreshold;

    public SessionGate(
            SessionGuardPort guard, SessionLimitsPort limits, UnaryOperator<String> canonicalizeArguments,
            MetricsPort metrics, int defaultToolLoopThreshold) {
        this.guard = guard;
        this.limits = limits;
        this.canonicalizeArguments = canonicalizeArguments;
        this.metrics = metrics;
        this.defaultToolLoopThreshold = defaultToolLoopThreshold;
    }

    public Check check(String keyId, Optional<SessionId> sessionId, List<ChatMessage> messages) {
        return check(keyId, sessionId, messages, RunLimits.NONE);
    }

    public Check check(String keyId, Optional<SessionId> sessionId, List<ChatMessage> messages, RunLimits requestedRun) {
        if (sessionId.isEmpty()) {
            return new Check.NoSession();
        }
        if (keyId == null) {
            return new Check.Untracked(sessionId.get());
        }
        SessionLimits keyLimits = limits.limitsFor(keyId);
        int loopThreshold = keyLimits.toolLoopThresholdOr(defaultToolLoopThreshold);
        if (ToolLoopDetector.detect(messages, canonicalizeArguments, loopThreshold).isPresent()) {
            return rejected(sessionId.get(), SessionRejection.TOOL_LOOP);
        }
        RunLimits run = Objects.requireNonNullElse(guard.fixRunLimits(keyId, sessionId.get(), requestedRun), RunLimits.NONE);
        SessionLimits effective = run.applyTo(keyLimits);
        return switch (guard.admit(keyId, sessionId.get(), effective)) {
            case SessionAdmission.Admitted admitted ->
                    new Check.Tracked(keyId, sessionId.get(), admitted.totals(), clamped(run, effective));
            case SessionAdmission.Rejected rejection ->
                    rejected(sessionId.get(), run.attribute(rejection.reason(), rejection.totals()));
        };
    }

    public Optional<SessionTotals> record(Check check, long tokens, BigDecimal costUsd) {
        if (check instanceof Check.Tracked tracked) {
            return guard.recordUsage(tracked.keyId(), tracked.sessionId(), tokens, costUsd);
        }
        return Optional.empty();
    }

    public void release(Check check) {
        if (check instanceof Check.Tracked tracked) {
            guard.releaseTurn(tracked.keyId(), tracked.sessionId());
        }
    }

    public static List<String> toolCallNames(List<ChatMessage> messages) {
        return messages.stream()
                .flatMap(message -> message.toolCalls().stream())
                .map(ToolCall::functionName)
                .toList();
    }

    private static RunLimits clamped(RunLimits run, SessionLimits effective) {
        return new RunLimits(
                run.budgetUsd() == null ? null : effective.maxSpendUsd(),
                run.maxSteps() == null ? null : effective.maxTurns());
    }

    private Check rejected(SessionId sessionId, SessionRejection reason) {
        metrics.sessionRejected(reason.errorCode());
        return new Check.Rejected(sessionId, reason);
    }
}
