package com.aether.gateway.core.domain.mcp;

import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public record McpAccessPolicy(Map<String, Set<String>> toolsByServer, OptionalInt toolCallsPerMinute) {

    public static final String ALL_TOOLS = "*";
    private static final Pattern TOOL_NAME = Pattern.compile("[A-Za-z0-9_.-]{1,128}");
    public static final McpAccessPolicy NONE = new McpAccessPolicy(Map.of());

    public McpAccessPolicy(Map<String, Set<String>> toolsByServer) {
        this(toolsByServer, OptionalInt.empty());
    }

    public McpAccessPolicy {
        toolCallsPerMinute = toolCallsPerMinute == null ? OptionalInt.empty() : toolCallsPerMinute;
        if (toolCallsPerMinute.isPresent() && toolCallsPerMinute.getAsInt() <= 0) {
            throw new IllegalArgumentException("tool_calls_per_minute must be a positive number, or null for no limit");
        }
        toolsByServer = toolsByServer == null ? Map.of() : toolsByServer.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(e -> validServer(e.getKey()), e -> validTools(e.getValue())));
    }

    public McpAccessPolicy withToolCallsPerMinute(int limit) {
        return new McpAccessPolicy(toolsByServer, OptionalInt.of(limit));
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
        tools.stream().filter(t -> !ALL_TOOLS.equals(t) && (t == null || !TOOL_NAME.matcher(t).matches())).findFirst()
                .ifPresent(t -> {
                    throw new IllegalArgumentException(
                            "tool name '" + t + "' must be 1-128 letters, digits, '_', '-' or '.', or '*' for every tool");
                });
        return Set.copyOf(tools);
    }
}
