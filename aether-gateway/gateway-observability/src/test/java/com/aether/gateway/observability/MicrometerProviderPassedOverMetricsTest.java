package com.aether.gateway.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerProviderPassedOverMetricsTest {

    @Test
    void countsRequestsPerProviderThatWasPassedOver() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordProviderPassedOver("openai");
        metrics.recordProviderPassedOver("openai");
        metrics.recordProviderPassedOver("groq");

        assertThat(registry.get("aether_gateway_provider_passed_over_total").tag("provider", "openai").counter().count()).isEqualTo(2);
        assertThat(registry.get("aether_gateway_provider_passed_over_total").tag("provider", "groq").counter().count()).isEqualTo(1);
    }
}
