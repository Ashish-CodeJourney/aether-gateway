package com.aether.gateway.core.domain;

import java.math.BigDecimal;
import java.util.Optional;

public record SessionLimits(BigDecimal maxSpendUsd, Long maxTurns, Long maxTokens, Integer toolLoopThreshold) {

    public static final SessionLimits NONE = new SessionLimits(null, null, null, null);

    public Optional<SessionRejection> breach(SessionTotals current) {
        if (maxSpendUsd != null && current.costUsd().compareTo(maxSpendUsd) >= 0) {
            return Optional.of(SessionRejection.BUDGET_EXCEEDED);
        }
        if (maxTokens != null && current.tokens() >= maxTokens) {
            return Optional.of(SessionRejection.BUDGET_EXCEEDED);
        }
        if (maxTurns != null && current.turns() >= maxTurns) {
            return Optional.of(SessionRejection.TURN_LIMIT);
        }
        return Optional.empty();
    }

    public int toolLoopThresholdOr(int defaultThreshold) {
        return toolLoopThreshold != null ? toolLoopThreshold : defaultThreshold;
    }
}
