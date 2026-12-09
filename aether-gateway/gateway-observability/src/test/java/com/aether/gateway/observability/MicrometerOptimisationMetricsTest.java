package com.aether.gateway.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerOptimisationMetricsTest {

    @Test
    void eachAppliedStepIsCountedWithItsEstimatedTokensSaved() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordOptimisation("whitespace", 30);
        metrics.recordOptimisation("whitespace", 12);
        metrics.recordOptimisation("output_cap", 0);

        assertThat(registry.get("aether_gateway_optimisations_applied_total").tag("step", "whitespace").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_optimisation_tokens_saved_total").tag("step", "whitespace").counter().count()).isEqualTo(42.0);
        assertThat(registry.get("aether_gateway_optimisations_applied_total").tag("step", "output_cap").counter().count()).isEqualTo(1.0);
    }
}
