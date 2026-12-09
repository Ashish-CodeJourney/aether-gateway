package com.aether.gateway.core.domain;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Issue #110: caller-declared limits for one agent run (a session), sent as
 * {@code X-Aether-Run-Budget-USD} and {@code X-Aether-Run-Max-Steps}. They can
 * only tighten the key's own session caps, never loosen them.
 */
public record RunLimits(BigDecimal budgetUsd, Long maxSteps) {

    public static final RunLimits NONE = new RunLimits(null, null);

    public static RunLimits fromHeaders(String budgetHeader, String stepsHeader) {
        return new RunLimits(parseBudget(budgetHeader), parseSteps(stepsHeader));
    }

    public boolean isEmpty() {
        return budgetUsd == null && maxSteps == null;
    }

    public RunLimits tightenedBy(RunLimits other) {
        return new RunLimits(lower(budgetUsd, other.budgetUsd), lower(maxSteps, other.maxSteps));
    }

    public SessionLimits applyTo(SessionLimits key) {
        return new SessionLimits(
                lower(key.maxSpendUsd(), budgetUsd), lower(key.maxTurns(), maxSteps), key.maxTokens(), key.toolLoopThreshold());
    }

    public Optional<BigDecimal> remainingBudgetUsd(SessionTotals totals) {
        return Optional.ofNullable(budgetUsd).map(budget -> budget.subtract(totals.costUsd()).max(BigDecimal.ZERO));
    }

    public Optional<Long> remainingSteps(SessionTotals totals) {
        return Optional.ofNullable(maxSteps).map(steps -> Math.max(0, steps - totals.turns()));
    }

    public SessionRejection attribute(SessionRejection reason, SessionTotals totals) {
        if (reason == SessionRejection.BUDGET_EXCEEDED && budgetUsd != null && totals.costUsd().compareTo(budgetUsd) >= 0) {
            return SessionRejection.RUN_BUDGET_EXCEEDED;
        }
        if (reason == SessionRejection.TURN_LIMIT && maxSteps != null && totals.turns() >= maxSteps) {
            return SessionRejection.RUN_STEP_LIMIT;
        }
        return reason;
    }

    private static BigDecimal parseBudget(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        BigDecimal value;
        try {
            value = new BigDecimal(header.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("X-Aether-Run-Budget-USD must be a positive decimal amount");
        }
        if (value.signum() <= 0) {
            throw new IllegalArgumentException("X-Aether-Run-Budget-USD must be a positive decimal amount");
        }
        return value;
    }

    private static Long parseSteps(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        long value;
        try {
            value = Long.parseLong(header.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("X-Aether-Run-Max-Steps must be a positive whole number");
        }
        if (value <= 0) {
            throw new IllegalArgumentException("X-Aether-Run-Max-Steps must be a positive whole number");
        }
        return value;
    }

    private static <T extends Comparable<T>> T lower(T a, T b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.compareTo(b) <= 0 ? a : b;
    }
}
