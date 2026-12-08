package com.aether.gateway.observability;

import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import com.aether.gateway.core.domain.mcp.McpToolCall;
import com.aether.gateway.core.port.McpToolCallLogPort;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class McpToolCallLogContract {

    private static final Instant T0 = Instant.parse("2026-12-01T10:00:00.123456Z");

    protected abstract McpToolCallLogPort log();

    private static McpToolCall call(String tool, McpCallOutcome outcome, Instant at, String sessionId) {
        return new McpToolCall(UUID.randomUUID(), UUID.randomUUID().toString(), "github", tool,
                "a".repeat(64), 42, outcome, sessionId, at);
    }

    @Test
    void aRecordedCallIsReadBackWhole() {
        McpToolCall call = call("search_issues", McpCallOutcome.OK, T0, "sess-1");

        log().record(call);

        assertThat(log().recent(10)).containsExactly(call);
    }

    @Test
    void callsWithoutAKeyOrSessionRoundTrip() {
        McpToolCall call = new McpToolCall(UUID.randomUUID(), null, "docs", "search", "b".repeat(64), 0,
                McpCallOutcome.DENIED, null, T0);

        log().record(call);

        assertThat(log().recent(10)).containsExactly(call);
    }

    @Test
    void recentReturnsTheNewestFirstUpToTheLimit() {
        log().record(call("first", McpCallOutcome.OK, T0, null));
        log().record(call("second", McpCallOutcome.TOOL_ERROR, T0.plusSeconds(1), null));
        log().record(call("third", McpCallOutcome.UPSTREAM_ERROR, T0.plusSeconds(2), null));

        assertThat(log().recent(2)).extracting(McpToolCall::tool).containsExactly("third", "second");
    }
}
