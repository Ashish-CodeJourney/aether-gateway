package com.aether.gateway.proxy.web;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

public record DeltaDto(
        @JsonInclude(JsonInclude.Include.NON_NULL) String content,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ToolCallDto> toolCalls,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) String reasoningContent,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ThinkingBlockDto> thinkingBlocks) {

    public DeltaDto(String content, List<ToolCallDto> toolCalls) {
        this(content, toolCalls, null, null);
    }

    public DeltaDto(String content) {
        this(content, null);
    }
}
