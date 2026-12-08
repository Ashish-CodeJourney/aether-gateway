package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.mcp.McpAccessPolicy;

import java.util.Optional;

public interface McpAccessPort {

    Optional<McpAccessPolicy> mcpAccessFor(String keyId);

    boolean updateMcpAccess(String keyId, McpAccessPolicy policy);
}
