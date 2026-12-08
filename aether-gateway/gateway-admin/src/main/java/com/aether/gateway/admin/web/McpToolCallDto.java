package com.aether.gateway.admin.web;

import com.fasterxml.jackson.annotation.JsonProperty;

public record McpToolCallDto(
        String id,
        @JsonProperty("api_key_id") String apiKeyId,
        String server,
        String tool,
        @JsonProperty("arguments_sha256") String argumentsSha256,
        @JsonProperty("duration_ms") long durationMs,
        String outcome,
        @JsonProperty("session_id") String sessionId,
        @JsonProperty("created_at") String createdAt) {
}
