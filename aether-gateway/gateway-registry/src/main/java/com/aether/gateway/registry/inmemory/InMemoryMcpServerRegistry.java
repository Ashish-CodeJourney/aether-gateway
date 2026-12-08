package com.aether.gateway.registry.inmemory;

import com.aether.gateway.core.domain.mcp.McpServer;
import com.aether.gateway.core.port.McpServerRegistryPort;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryMcpServerRegistry implements McpServerRegistryPort {

    private final Map<String, McpServer> servers = new ConcurrentHashMap<>();

    @Override
    public boolean register(McpServer server) {
        return servers.putIfAbsent(server.name(), server) == null;
    }

    @Override
    public Optional<McpServer> find(String name) {
        return Optional.ofNullable(name).map(servers::get);
    }

    @Override
    public List<McpServer> list() {
        return servers.values().stream().sorted(Comparator.comparing(McpServer::name)).toList();
    }

    @Override
    public boolean delete(String name) {
        return name != null && servers.remove(name) != null;
    }
}
