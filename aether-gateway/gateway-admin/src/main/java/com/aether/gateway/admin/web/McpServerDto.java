package com.aether.gateway.admin.web;

import com.fasterxml.jackson.annotation.JsonProperty;

public record McpServerDto(
        String name,
        String url,
        @JsonProperty("credential_env") String credentialEnv,
        @JsonProperty("created_at") String createdAt) {
}
