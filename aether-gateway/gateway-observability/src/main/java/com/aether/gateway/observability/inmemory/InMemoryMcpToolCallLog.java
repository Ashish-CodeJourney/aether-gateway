package com.aether.gateway.observability.inmemory;

import com.aether.gateway.core.domain.mcp.McpToolCall;
import com.aether.gateway.core.port.McpToolCallLogPort;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

public class InMemoryMcpToolCallLog implements McpToolCallLogPort {

    private final int capacity;
    private final Deque<McpToolCall> newestFirst = new ArrayDeque<>();

    public InMemoryMcpToolCallLog(int capacity) {
        this.capacity = capacity;
    }

    @Override
    public synchronized void record(McpToolCall call) {
        newestFirst.addFirst(call);
        if (newestFirst.size() > capacity) {
            newestFirst.removeLast();
        }
    }

    @Override
    public synchronized List<McpToolCall> recent(int limit) {
        return newestFirst.stream().limit(Math.max(0, limit)).toList();
    }
}
