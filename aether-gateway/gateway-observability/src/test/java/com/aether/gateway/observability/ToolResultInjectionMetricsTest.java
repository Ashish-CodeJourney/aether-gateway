package com.aether.gateway.observability;

import com.aether.gateway.core.domain.injection.InjectionMode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ToolResultInjectionMetricsTest {

    @Test
    void countsDetectionsPerRuleAndAction() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordToolResultInjection(Map.of("ignore_instructions", 2L, "hidden_unicode", 1L), InjectionMode.FLAG);
        metrics.recordToolResultInjection(Map.of("ignore_instructions", 1L), InjectionMode.BLOCK);

        assertThat(count(registry, "ignore_instructions", "flag")).isEqualTo(2.0);
        assertThat(count(registry, "hidden_unicode", "flag")).isEqualTo(1.0);
        assertThat(count(registry, "ignore_instructions", "block")).isEqualTo(1.0);
    }

    @Test
    void countsClassifierOutcomes() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordToolResultClassifier("fail_open");
        metrics.recordToolResultClassifier("fail_open");
        metrics.recordToolResultClassifier("injection");

        assertThat(registry.get("aether_gateway_tool_result_classifier_total").tag("outcome", "fail_open").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_tool_result_classifier_total").tag("outcome", "injection").counter().count()).isEqualTo(1.0);
    }

    private static double count(SimpleMeterRegistry registry, String rule, String action) {
        return registry.get("aether_gateway_tool_result_injection_total").tag("rule", rule).tag("action", action).counter().count();
    }
}
