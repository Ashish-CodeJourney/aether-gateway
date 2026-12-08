package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.mcp.McpServer;

import java.util.List;
import java.util.Optional;

public interface McpServerRegistryPort {

    boolean register(McpServer server);

    Optional<McpServer> find(String name);

    List<McpServer> list();

    boolean delete(String name);
}
