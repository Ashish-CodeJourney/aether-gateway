package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.mcp.McpToolCall;

import java.util.List;

public interface McpToolCallLogPort {

    void record(McpToolCall call);

    List<McpToolCall> recent(int limit);
}
