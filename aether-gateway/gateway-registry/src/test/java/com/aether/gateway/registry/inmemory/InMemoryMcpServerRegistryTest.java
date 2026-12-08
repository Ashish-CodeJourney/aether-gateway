package com.aether.gateway.registry.inmemory;

import com.aether.gateway.core.port.McpServerRegistryPort;
import com.aether.gateway.registry.McpServerRegistryContract;

class InMemoryMcpServerRegistryTest extends McpServerRegistryContract {

    private final InMemoryMcpServerRegistry registry = new InMemoryMcpServerRegistry();

    @Override
    protected McpServerRegistryPort registry() {
        return registry;
    }
}
