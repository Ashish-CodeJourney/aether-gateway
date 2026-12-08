package com.aether.gateway.proxy.web.mcp;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import com.aether.gateway.core.domain.mcp.McpToolCall;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

final class McpRequestLogEntries {

    private McpRequestLogEntries() {
    }

    static RequestLogEntry of(McpToolCall call) {
        boolean ok = call.outcome() == McpCallOutcome.OK;
        return new RequestLogEntry(
                call.id(), uuidOrNull(call.apiKeyId()), null, "mcp/" + call.server(), "mcp", call.server(),
                null, null, false, null, null, null, null, null, null,
                null, (int) Math.min(Integer.MAX_VALUE, call.durationMs()), 1, List.of(),
                ok ? "OK" : "ERROR", ok ? null : "mcp_" + call.outcome().wireName(), call.createdAt(),
                call.sessionId(), List.of(call.tool()));
    }

    private static UUID uuidOrNull(String keyId) {
        try {
            return Optional.ofNullable(keyId).map(UUID::fromString).orElse(null);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
