package com.aether.gateway.proxy.web.mcp;

public record McpProxySettings(int maxResponseBytes, boolean piiScreening) {

    public static final McpProxySettings DEFAULTS = new McpProxySettings(10 * 1024 * 1024, false);

    public McpProxySettings {
        if (maxResponseBytes <= 0) {
            throw new IllegalArgumentException("aether.mcp.max-response-bytes must be positive");
        }
    }
}
