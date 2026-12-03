package com.aether.gateway.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerUnpricedMetricsTest {

    @Test
    void eachUnpricedRequestIsCountedUnderItsProviderAndModel() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.unpricedRequest("groq-main", "llama-x");
        metrics.unpricedRequest("groq-main", "llama-x");
        metrics.unpricedRequest("mistral-main", "small");

        assertThat(registry.get("aether_gateway_unpriced_requests_total").tags("provider", "groq-main", "model", "llama-x").counter().count())
                .isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_unpriced_requests_total").tags("provider", "mistral-main", "model", "small").counter().count())
                .isEqualTo(1.0);
    }
}
