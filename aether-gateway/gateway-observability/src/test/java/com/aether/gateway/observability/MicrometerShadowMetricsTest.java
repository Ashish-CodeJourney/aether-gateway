package com.aether.gateway.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerShadowMetricsTest {

    @Test
    void shadowCallsAreCountedByRouteAndOutcomeAndTheirCostIsTotalled() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordShadow("chat", "ok");
        metrics.recordShadow("chat", "ok");
        metrics.recordShadow("chat", "skipped_budget");
        metrics.recordShadowCost("chat", 0.25);
        metrics.recordShadowCost("chat", 0.5);

        assertThat(registry.get("aether_gateway_shadow_requests_total").tags("route", "chat", "outcome", "ok").counter().count())
                .isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_shadow_requests_total").tags("route", "chat", "outcome", "skipped_budget").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("aether_gateway_shadow_cost_usd_total").tags("route", "chat").counter().count()).isEqualTo(0.75);
    }
}
