package com.aether.gateway.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerSessionMetricsTest {

    @Test
    void eachSessionRejectionIsCountedUnderItsReason() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.sessionRejected("tool_loop_detected");
        metrics.sessionRejected("tool_loop_detected");
        metrics.sessionRejected("session_turn_limit");

        assertThat(registry.get("aether_gateway_session_rejections_total").tag("reason", "tool_loop_detected").counter().count())
                .isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_session_rejections_total").tag("reason", "session_turn_limit").counter().count())
                .isEqualTo(1.0);
    }
}
