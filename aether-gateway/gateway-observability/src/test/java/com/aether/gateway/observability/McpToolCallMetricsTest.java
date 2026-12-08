package com.aether.gateway.observability;

import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class McpToolCallMetricsTest {

    @Test
    void countsToolCallsPerServerToolAndOutcome() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordMcpToolCall("github", "search_issues", McpCallOutcome.OK, Duration.ofMillis(40));
        metrics.recordMcpToolCall("github", "search_issues", McpCallOutcome.OK, Duration.ofMillis(60));
        metrics.recordMcpToolCall("github", "delete_repo", McpCallOutcome.DENIED, Duration.ZERO);

        assertThat(registry.get("aether_gateway_mcp_tool_calls_total")
                .tags("server", "github", "tool", "search_issues", "outcome", "ok").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("aether_gateway_mcp_tool_calls_total")
                .tags("server", "github", "tool", "delete_repo", "outcome", "denied").counter().count()).isEqualTo(1.0);
    }

    @Test
    void timesToolCallsPerServerAndOutcome() {
        var registry = new SimpleMeterRegistry();

        new MicrometerMetricsAdapter(registry).recordMcpToolCall("docs", "search", McpCallOutcome.TOOL_ERROR, Duration.ofMillis(250));

        var timer = registry.get("aether_gateway_mcp_tool_call_duration").tags("server", "docs", "outcome", "tool_error").timer();
        assertThat(timer.count()).isEqualTo(1);
        assertThat(timer.totalTime(TimeUnit.MILLISECONDS)).isEqualTo(250.0);
    }
}
