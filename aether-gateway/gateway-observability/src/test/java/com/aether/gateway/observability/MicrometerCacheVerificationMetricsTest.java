package com.aether.gateway.observability;

import com.aether.gateway.core.domain.cache.SemanticCacheJudge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerCacheVerificationMetricsTest {

    @Test
    void eachJudgeVerdictIsCountedAndTimedByRouteAndOutcome() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordCacheVerification("chat", SemanticCacheJudge.Verdict.REJECTED, Duration.ofMillis(40));
        metrics.recordCacheVerification("chat", SemanticCacheJudge.Verdict.REJECTED, Duration.ofMillis(60));
        metrics.recordCacheVerification("chat", SemanticCacheJudge.Verdict.TIMEOUT, Duration.ofMillis(500));

        assertThat(registry.get("aether_gateway_cache_verifications_total")
                .tags("route", "chat", "outcome", "rejected").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_cache_verifications_total")
                .tags("route", "chat", "outcome", "timeout").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("aether_gateway_cache_verification_duration")
                .tags("route", "chat").timer().count()).isEqualTo(3);
    }
}
