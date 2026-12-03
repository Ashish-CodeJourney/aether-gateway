package com.aether.gateway.core.domain;

import java.math.BigDecimal;

public record SessionTotals(long turns, long tokens, BigDecimal costUsd) {

    public static final SessionTotals EMPTY = new SessionTotals(0, 0, BigDecimal.ZERO);

    public SessionTotals {
        costUsd = costUsd == null ? BigDecimal.ZERO : costUsd;
    }

    public SessionTotals plusTurn() {
        return new SessionTotals(turns + 1, tokens, costUsd);
    }

    public SessionTotals minusTurn() {
        return new SessionTotals(Math.max(0, turns - 1), tokens, costUsd);
    }

    public SessionTotals plusUsage(long addedTokens, BigDecimal addedCostUsd) {
        return new SessionTotals(turns, tokens + addedTokens, costUsd.add(addedCostUsd));
    }
}
