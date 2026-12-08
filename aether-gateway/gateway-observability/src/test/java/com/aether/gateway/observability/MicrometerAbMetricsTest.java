package com.aether.gateway.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerAbMetricsTest {

    @Test
    void eachAbAssignmentIsCountedByRouteAndArm() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordAbAssignment("chat-ab", "candidate");
        metrics.recordAbAssignment("chat-ab", "candidate");
        metrics.recordAbAssignment("chat-ab", "control");

        assertThat(registry.get("aether_gateway_ab_assignments_total")
                .tags("route", "chat-ab", "arm", "candidate").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_ab_assignments_total")
                .tags("route", "chat-ab", "arm", "control").counter().count()).isEqualTo(1.0);
    }
}
