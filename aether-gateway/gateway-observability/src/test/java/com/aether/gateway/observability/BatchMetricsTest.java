package com.aether.gateway.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BatchMetricsTest {

    @Test
    void countsBatchesCreatedPerProvider() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordBatchCreated("anthropic");
        metrics.recordBatchCreated("anthropic");

        assertThat(registry.get("aether_gateway_batches_created_total").tags("provider", "anthropic").counter().count())
                .isEqualTo(2.0);
    }

    @Test
    void countsSettledBatchesWithTheirTokensAndCost() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordBatchSettled("openai", "completed", 100, 40, 0.25);
        metrics.recordBatchSettled("openai", "failed", 0, 0, 0);

        assertThat(registry.get("aether_gateway_batches_settled_total").tags("provider", "openai", "status", "completed")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("aether_gateway_batches_settled_total").tags("provider", "openai", "status", "failed")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("aether_gateway_batch_tokens_total").tags("provider", "openai", "direction", "input")
                .counter().count()).isEqualTo(100.0);
        assertThat(registry.get("aether_gateway_batch_tokens_total").tags("provider", "openai", "direction", "output")
                .counter().count()).isEqualTo(40.0);
        assertThat(registry.get("aether_gateway_batch_cost_usd_total").tags("provider", "openai").counter().count())
                .isEqualTo(0.25);
    }
}
