package com.aether.gateway.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class MicrometerFeatureMetricsTest {

    @Test
    void featureAttributedRequestsAndTheirCostAreCountedPerFeature() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordFeatureRequest("search", 0.25);
        metrics.recordFeatureRequest("search", 0.5);
        metrics.recordFeatureRequest("doc-summary", 1.0);

        assertThat(registry.get("aether_gateway_feature_requests_total").tags("feature", "search").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_feature_cost_usd_total").tags("feature", "search").counter().count())
                .isCloseTo(0.75, within(1e-9));
        assertThat(registry.get("aether_gateway_feature_cost_usd_total").tags("feature", "doc-summary").counter().count())
                .isCloseTo(1.0, within(1e-9));
    }
}
