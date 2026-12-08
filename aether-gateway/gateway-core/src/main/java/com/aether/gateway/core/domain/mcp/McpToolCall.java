package com.aether.gateway.core.domain.mcp;

import java.time.Instant;
import java.util.UUID;

public record McpToolCall(
        UUID id,
        String apiKeyId,
        String server,
        String tool,
        String argumentsSha256,
        long durationMs,
        McpCallOutcome outcome,
        String sessionId,
        Instant createdAt) {
}
