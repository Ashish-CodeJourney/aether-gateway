package com.aether.gateway.observability;

import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PiiDetectionMetricsTest {

    @Test
    void countsDetectionsPerCategoryAndAction() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordPiiDetections(Map.of(PiiCategory.EMAIL, 2L, PiiCategory.SSN, 1L), PiiMode.REDACT);
        metrics.recordPiiDetections(Map.of(PiiCategory.EMAIL, 1L), PiiMode.REDACT);
        metrics.recordPiiDetections(Map.of(PiiCategory.EMAIL, 4L), PiiMode.BLOCK);

        assertThat(count(registry, "email", "redact")).isEqualTo(3.0);
        assertThat(count(registry, "ssn", "redact")).isEqualTo(1.0);
        assertThat(count(registry, "email", "block")).isEqualTo(4.0);
    }

    @Test
    void recordsNoSeriesWhenNothingWasDetected() {
        var registry = new SimpleMeterRegistry();

        new MicrometerMetricsAdapter(registry).recordPiiDetections(Map.of(), PiiMode.MASK);

        assertThat(registry.find("aether_gateway_pii_detections_total").counters()).isEmpty();
    }

    @Test
    void tagsCarryOnlyCategoryAndActionNeverValues() {
        var registry = new SimpleMeterRegistry();

        new MicrometerMetricsAdapter(registry).recordPiiDetections(Map.of(PiiCategory.SECRET, 1L), PiiMode.MASK);

        Meter.Id id = registry.get("aether_gateway_pii_detections_total").counter().getId();
        assertThat(id.getTags()).extracting(tag -> tag.getKey()).containsExactlyInAnyOrder("category", "action");
    }

    private static double count(SimpleMeterRegistry registry, String category, String action) {
        return registry.get("aether_gateway_pii_detections_total").tag("category", category).tag("action", action).counter().count();
    }
}
