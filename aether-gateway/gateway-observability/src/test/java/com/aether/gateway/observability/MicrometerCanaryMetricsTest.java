package com.aether.gateway.observability;

import com.aether.gateway.core.domain.canary.CanaryMode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerCanaryMetricsTest {

    @Test
    void eachLeakIsCountedByRouteAndAction() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordCanaryLeak("chat", CanaryMode.FLAG);
        metrics.recordCanaryLeak("chat", CanaryMode.FLAG);
        metrics.recordCanaryLeak("chat", CanaryMode.BLOCK);

        assertThat(registry.get("aether_gateway_canary_leaks_total").tags("route", "chat", "action", "flag").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_canary_leaks_total").tags("route", "chat", "action", "block").counter().count()).isEqualTo(1.0);
    }
}
