package com.aether.gateway.core.domain.mcp;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public record McpAccessPolicy(Map<String, Set<String>> toolsByServer) {

    public static final String ALL_TOOLS = "*";
    public static final McpAccessPolicy NONE = new McpAccessPolicy(Map.of());

    public McpAccessPolicy {
        toolsByServer = toolsByServer == null ? Map.of() : toolsByServer.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(e -> validServer(e.getKey()), e -> validTools(e.getValue())));
    }

    public boolean allowsServer(String server) {
        return toolsByServer.containsKey(server);
    }

    public boolean allowsTool(String server, String tool) {
        Set<String> tools = toolsByServer.getOrDefault(server, Set.of());
        return tools.contains(ALL_TOOLS) || tools.contains(tool);
    }

    private static String validServer(String server) {
        if (!McpServer.isValidName(server)) {
            throw new IllegalArgumentException("'" + server + "' is not a valid MCP server name");
        }
        return server;
    }

    private static Set<String> validTools(Set<String> tools) {
        if (tools == null) {
            return Set.of();
        }
        if (tools.stream().anyMatch(t -> t == null || t.isBlank())) {
            throw new IllegalArgumentException("a tool name must not be blank");
        }
        return Set.copyOf(tools);
    }
}
