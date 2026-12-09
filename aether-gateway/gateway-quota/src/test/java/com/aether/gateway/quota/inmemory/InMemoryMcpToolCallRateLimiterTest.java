package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.McpToolCallRateLimitPort;
import com.aether.gateway.quota.McpToolCallRateLimitContract;

class InMemoryMcpToolCallRateLimiterTest extends McpToolCallRateLimitContract {

    private final InMemoryMcpToolCallRateLimiter store = new InMemoryMcpToolCallRateLimiter();

    @Override
    protected McpToolCallRateLimitPort limiter() {
        return store;
    }
}
