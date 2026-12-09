package com.aether.gateway.observability;

import com.aether.gateway.core.domain.tiering.Tier;
import com.aether.gateway.core.domain.tiering.TierDecision;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerTierMetricsTest {

    @Test
    void eachTierDecisionIsCountedByRouteClassifiedAndServingTierAndSource() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordTierDecision("smart", new TierDecision(Tier.CHEAP, Tier.STRONG, "smart-strong", TierDecision.Source.SHADOW));
        metrics.recordTierDecision("smart", new TierDecision(Tier.CHEAP, Tier.STRONG, "smart-strong", TierDecision.Source.SHADOW));
        metrics.recordTierDecision("smart", new TierDecision(Tier.CHEAP, Tier.CHEAP, "smart-cheap", TierDecision.Source.CLASSIFIER));

        assertThat(registry.get("aether_gateway_tier_decisions_total")
                .tags("route", "smart", "classified", "cheap", "tier", "strong", "source", "shadow").counter().count())
                .isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_tier_decisions_total")
                .tags("route", "smart", "classified", "cheap", "tier", "cheap", "source", "classifier").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void estimatedTierSavingsAreSummedPerRoute() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordTierSavings("smart", 0.25);
        metrics.recordTierSavings("smart", 0.0);
        metrics.recordTierSavings("smart", 0.5);

        assertThat(registry.get("aether_gateway_tier_savings_usd_total").tags("route", "smart").counter().count())
                .isEqualTo(0.75);
    }
}
