package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class SessionLimitsTest {

    private static SessionTotals totals(long turns, long tokens, String costUsd) {
        return new SessionTotals(turns, tokens, new BigDecimal(costUsd));
    }

    private static SessionLimits spendCap(String usd) {
        return new SessionLimits(new BigDecimal(usd), null, null, null);
    }

    private static SessionLimits turnCap(long turns) {
        return new SessionLimits(null, turns, null, null);
    }

    private static SessionLimits tokenCap(long tokens) {
        return new SessionLimits(null, null, tokens, null);
    }

    @Test
    void noLimitsNeverBreach() {
        assertThat(SessionLimits.NONE.breach(totals(1_000_000, 1_000_000, "1000000"))).isEmpty();
    }

    @Test
    void spendBelowTheCapIsAllowed() {
        assertThat(spendCap("1.00").breach(totals(1, 0, "0.99"))).isEmpty();
    }

    @Test
    void spendReachingTheCapExactlyBlocksTheNextTurn() {
        assertThat(spendCap("1.00").breach(totals(1, 0, "1.00"))).contains(SessionRejection.BUDGET_EXCEEDED);
    }

    @Test
    void turnsBelowTheCapAreAllowed() {
        assertThat(turnCap(3).breach(totals(2, 0, "0"))).isEmpty();
    }

    @Test
    void turnsReachingTheCapBlockTheNextTurn() {
        assertThat(turnCap(3).breach(totals(3, 0, "0"))).contains(SessionRejection.TURN_LIMIT);
    }

    @Test
    void tokensBelowTheCapAreAllowed() {
        assertThat(tokenCap(100).breach(totals(1, 99, "0"))).isEmpty();
    }

    @Test
    void tokensReachingTheCapCountAsABudgetBreach() {
        assertThat(tokenCap(100).breach(totals(1, 100, "0"))).contains(SessionRejection.BUDGET_EXCEEDED);
    }

    @Test
    void aBudgetBreachTakesPrecedenceOverATurnBreach() {
        var limits = new SessionLimits(new BigDecimal("1"), 1L, null, null);

        assertThat(limits.breach(totals(1, 0, "1"))).contains(SessionRejection.BUDGET_EXCEEDED);
    }

    @Test
    void rejectionsCarryTheirWireErrorCodes() {
        assertThat(SessionRejection.BUDGET_EXCEEDED.errorCode()).isEqualTo("session_budget_exceeded");
        assertThat(SessionRejection.TURN_LIMIT.errorCode()).isEqualTo("session_turn_limit");
        assertThat(SessionRejection.TOOL_LOOP.errorCode()).isEqualTo("tool_loop_detected");
        assertThat(SessionRejection.STORE_UNAVAILABLE.errorCode()).isEqualTo("session_store_unavailable");
    }

    @Test
    void addingATurnAccumulatesTokensAndCost() {
        assertThat(totals(1, 10, "0.10").plusUsage(5, new BigDecimal("0.05")))
                .isEqualTo(totals(1, 15, "0.15"));
    }

    @Test
    void theToolLoopThresholdFallsBackToTheDefaultWhenUnset() {
        assertThat(SessionLimits.NONE.toolLoopThresholdOr(5)).isEqualTo(5);
        assertThat(new SessionLimits(null, null, null, 2).toolLoopThresholdOr(5)).isEqualTo(2);
    }
}
