package com.aether.gateway.core.domain.mcp;

import java.util.Locale;

public enum McpCallOutcome {
    OK,
    TOOL_ERROR,
    DENIED,
    UPSTREAM_ERROR;

    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static McpCallOutcome parse(String wireName) {
        return valueOf(wireName.toUpperCase(Locale.ROOT));
    }
}
