package com.aether.gateway.core.domain.experiment;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class ArmStatsTest {

    @Test
    void reportsErrorRateAndAverageLatencyAndCostPerRequest() {
        ArmStats stats = new ArmStats("chat", "control", 4, 1, 400, new BigDecimal("0.020"));

        assertThat(stats.errorRate()).isEqualTo(0.25);
        assertThat(stats.averageLatencyMs()).isEqualTo(100.0);
        assertThat(stats.averageCostUsd()).isEqualByComparingTo("0.005");
    }

    @Test
    void anArmWithNoRequestsHasZeroRates() {
        ArmStats stats = new ArmStats("chat", "control", 0, 0, 0, BigDecimal.ZERO);

        assertThat(stats.errorRate()).isZero();
        assertThat(stats.averageLatencyMs()).isZero();
        assertThat(stats.averageCostUsd()).isEqualByComparingTo("0");
    }
}
