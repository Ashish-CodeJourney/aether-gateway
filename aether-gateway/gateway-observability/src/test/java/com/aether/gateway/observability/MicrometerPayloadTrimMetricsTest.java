package com.aether.gateway.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerPayloadTrimMetricsTest {

    @Test
    void trimmedBytesAccumulateInOneCounter() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordPayloadTrimmed(400);
        metrics.recordPayloadTrimmed(100);

        assertThat(registry.get("aether_gateway_payload_trimmed_bytes_total").counter().count()).isEqualTo(500.0);
    }
}
