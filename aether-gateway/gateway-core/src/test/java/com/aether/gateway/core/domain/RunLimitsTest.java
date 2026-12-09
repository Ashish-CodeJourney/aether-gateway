package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunLimitsTest {

    @Test
    void absentHeadersMeanNoRunLimits() {
        assertThat(RunLimits.fromHeaders(null, null)).isEqualTo(RunLimits.NONE);
        assertThat(RunLimits.fromHeaders(" ", "")).isEqualTo(RunLimits.NONE);
        assertThat(RunLimits.NONE.isEmpty()).isTrue();
    }

    @Test
    void headersAreParsed() {
        RunLimits limits = RunLimits.fromHeaders("0.50", "40");

        assertThat(limits.budgetUsd()).isEqualByComparingTo("0.50");
        assertThat(limits.maxSteps()).isEqualTo(40L);
        assertThat(limits.isEmpty()).isFalse();
    }

    @Test
    void malformedOrNonPositiveValuesAreRefused() {
        assertThatThrownBy(() -> RunLimits.fromHeaders("abc", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RunLimits.fromHeaders("0", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RunLimits.fromHeaders(null, "-1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RunLimits.fromHeaders(null, "1.5")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tighteningKeepsTheLowerOfEachLimit() {
        RunLimits fixed = new RunLimits(new BigDecimal("0.50"), 40L);

        assertThat(fixed.tightenedBy(new RunLimits(new BigDecimal("1.00"), 10L)))
                .isEqualTo(new RunLimits(new BigDecimal("0.50"), 10L));
        assertThat(fixed.tightenedBy(RunLimits.NONE)).isEqualTo(fixed);
        assertThat(RunLimits.NONE.tightenedBy(fixed)).isEqualTo(fixed);
    }

    @Test
    void runLimitsNeverLoosenTheKeysSessionCaps() {
        SessionLimits key = new SessionLimits(new BigDecimal("0.20"), 100L, 5000L, 4);

        SessionLimits effective = new RunLimits(new BigDecimal("0.50"), 40L).applyTo(key);

        assertThat(effective).isEqualTo(new SessionLimits(new BigDecimal("0.20"), 40L, 5000L, 4));
        assertThat(RunLimits.NONE.applyTo(key)).isEqualTo(key);
    }

    @Test
    void remainingBudgetAndStepsAreNeverNegative() {
        RunLimits limits = new RunLimits(new BigDecimal("0.50"), 3L);

        assertThat(limits.remainingBudgetUsd(new SessionTotals(1, 0, new BigDecimal("0.20")))).hasValueSatisfying(
                v -> assertThat(v).isEqualByComparingTo("0.30"));
        assertThat(limits.remainingBudgetUsd(new SessionTotals(1, 0, new BigDecimal("0.70")))).hasValueSatisfying(
                v -> assertThat(v).isEqualByComparingTo("0"));
        assertThat(limits.remainingSteps(new SessionTotals(2, 0, BigDecimal.ZERO))).contains(1L);
        assertThat(limits.remainingSteps(new SessionTotals(5, 0, BigDecimal.ZERO))).contains(0L);
        assertThat(RunLimits.NONE.remainingSteps(SessionTotals.EMPTY)).isEmpty();
        assertThat(RunLimits.NONE.remainingBudgetUsd(SessionTotals.EMPTY)).isEmpty();
    }

    @Test
    void aBreachCausedByTheRunIsReportedAsARunRejection() {
        RunLimits limits = new RunLimits(new BigDecimal("0.50"), 3L);

        assertThat(limits.attribute(SessionRejection.BUDGET_EXCEEDED, new SessionTotals(1, 0, new BigDecimal("0.50"))))
                .isEqualTo(SessionRejection.RUN_BUDGET_EXCEEDED);
        assertThat(limits.attribute(SessionRejection.TURN_LIMIT, new SessionTotals(3, 0, BigDecimal.ZERO)))
                .isEqualTo(SessionRejection.RUN_STEP_LIMIT);
        assertThat(limits.attribute(SessionRejection.BUDGET_EXCEEDED, new SessionTotals(1, 999, new BigDecimal("0.10"))))
                .isEqualTo(SessionRejection.BUDGET_EXCEEDED);
        assertThat(limits.attribute(SessionRejection.TOOL_LOOP, new SessionTotals(3, 0, BigDecimal.ONE)))
                .isEqualTo(SessionRejection.TOOL_LOOP);
        assertThat(RunLimits.NONE.attribute(SessionRejection.TURN_LIMIT, new SessionTotals(3, 0, BigDecimal.ZERO)))
                .isEqualTo(SessionRejection.TURN_LIMIT);
    }
}
