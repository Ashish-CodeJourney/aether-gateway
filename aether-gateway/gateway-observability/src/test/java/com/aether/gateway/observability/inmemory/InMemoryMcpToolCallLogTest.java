package com.aether.gateway.observability.inmemory;

import com.aether.gateway.core.port.McpToolCallLogPort;
import com.aether.gateway.observability.McpToolCallLogContract;

class InMemoryMcpToolCallLogTest extends McpToolCallLogContract {

    private final InMemoryMcpToolCallLog log = new InMemoryMcpToolCallLog(100);

    @Override
    protected McpToolCallLogPort log() {
        return log;
    }
}
