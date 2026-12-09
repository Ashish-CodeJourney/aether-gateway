package com.aether.gateway.core.domain.experiment;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ShadowPolicyTest {

    private static ShadowPolicy shadowing(double percent) {
        return new ShadowPolicy("chat-v2", percent, new BigDecimal("5.00"), Optional.empty());
    }

    @Test
    void aboutTenPercentOfRequestsAreMirroredAtTenPercent() {
        ShadowPolicy policy = shadowing(10);

        long mirrored = IntStream.range(0, 10_000)
                .filter(i -> policy.mirrors(UUID.randomUUID().toString()))
                .count();

        assertThat(mirrored).isBetween(800L, 1200L);
    }

    @Test
    void theSameRequestIdIsAlwaysSampledTheSameWay() {
        ShadowPolicy policy = shadowing(50);
        String requestId = UUID.randomUUID().toString();

        boolean first = policy.mirrors(requestId);

        IntStream.range(0, 20).forEach(i -> assertThat(policy.mirrors(requestId)).isEqualTo(first));
    }

    @Test
    void zeroPercentMirrorsNothingAndHundredMirrorsEverything() {
        assertThat(IntStream.range(0, 1000).anyMatch(i -> shadowing(0).mirrors("r" + i))).isFalse();
        assertThat(IntStream.range(0, 1000).allMatch(i -> shadowing(100).mirrors("r" + i))).isTrue();
    }

    @Test
    void rejectsAPercentOutsideZeroToHundred() {
        assertThatThrownBy(() -> shadowing(101)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> shadowing(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void needsACandidateRouteAndANonNegativeBudget() {
        assertThatThrownBy(() -> new ShadowPolicy(" ", 10, BigDecimal.ONE, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ShadowPolicy("chat-v2", 10, new BigDecimal("-1"), Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theBudgetAllowsCallsOnlyWhileTodaysSpendIsBelowIt() {
        ShadowPolicy policy = shadowing(10);

        assertThat(policy.withinBudget(new BigDecimal("4.99"))).isTrue();
        assertThat(policy.withinBudget(new BigDecimal("5.00"))).isFalse();
    }
}
