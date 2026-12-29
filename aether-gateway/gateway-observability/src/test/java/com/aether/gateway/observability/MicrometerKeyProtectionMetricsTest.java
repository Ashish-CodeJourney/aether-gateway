package com.aether.gateway.observability;

import com.aether.gateway.core.domain.anomaly.AnomalyAction;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerKeyProtectionMetricsTest {

    @Test
    void keyRefusalsAreCountedByReason() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordKeyRefusal("ip_not_allowed");
        metrics.recordKeyRefusal("ip_not_allowed");
        metrics.recordKeyRefusal("key_paused_anomaly");

        assertThat(registry.get("aether_gateway_key_refusals_total").tag("reason", "ip_not_allowed").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_key_refusals_total").tag("reason", "key_paused_anomaly").counter().count()).isEqualTo(1.0);
    }

    @Test
    void whatCouldNotBeSettledIsCountedByWhatItWas() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordQuotaSettleFailure("tokens");
        metrics.recordQuotaSettleFailure("concurrency_slot");
        metrics.recordQuotaSettleFailure("tokens");

        assertThat(registry.get("aether_gateway_quota_settle_failures_total").tag("what", "tokens").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_quota_settle_failures_total").tag("what", "concurrency_slot").counter().count()).isEqualTo(1.0);
    }

    @Test
    void spendAnomaliesAreCountedByAction() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordSpendAnomaly(AnomalyAction.BLOCK);

        assertThat(registry.get("aether_gateway_spend_anomalies_total").tag("action", "block").counter().count()).isEqualTo(1.0);
    }
}
