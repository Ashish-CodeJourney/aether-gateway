package com.aether.gateway.core.domain;

import java.util.List;
import java.util.stream.Collectors;

/**
 * {@code toolCalls} is set on an assistant turn that asked for tools to be
 * run; {@code toolCallId} on a {@code role: "tool"} turn carrying one call's
 * result. An assistant turn that only calls tools has no text, which this
 * model represents as an empty {@code content} rather than null so every
 * existing content consumer (cache key, token estimate) keeps working.
 * {@code content} holds the text parts; images and documents travel as
 * {@code attachments}, which adapters place before the text.
 */
public record ChatMessage(
        String role, String content, List<ToolCall> toolCalls, String toolCallId, CacheControl cacheControl, List<ThinkingBlock> thinkingBlocks,
        List<Attachment> attachments) {
    public ChatMessage {
        if (role == null || role.isBlank()) {
            throw new IllegalArgumentException("role must not be blank");
        }
        if (content == null) {
            throw new IllegalArgumentException("content must not be null");
        }
        if ("tool".equals(role) && (toolCallId == null || toolCallId.isBlank())) {
            throw new IllegalArgumentException("a tool message must carry the tool_call_id it answers");
        }
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        thinkingBlocks = thinkingBlocks == null ? List.of() : List.copyOf(thinkingBlocks);
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }

    public ChatMessage(
            String role, String content, List<ToolCall> toolCalls, String toolCallId, CacheControl cacheControl, List<ThinkingBlock> thinkingBlocks) {
        this(role, content, toolCalls, toolCallId, cacheControl, thinkingBlocks, List.of());
    }

    public ChatMessage(String role, String content, List<ToolCall> toolCalls, String toolCallId) {
        this(role, content, toolCalls, toolCallId, null, List.of(), List.of());
    }

    public ChatMessage(String role, String content) {
        this(role, content, List.of(), null);
    }

    /** Instructions for the model. */
    public static ChatMessage system(String text) {
        return new ChatMessage("system", text);
    }

    /** What the user says. */
    public static ChatMessage user(String text) {
        return new ChatMessage("user", text);
    }

    /** What the model answered. */
    public static ChatMessage assistant(String text) {
        return new ChatMessage("assistant", text);
    }

    /** An answer that asked for tools to be run; {@code text} is empty when that is all it did. */
    public static ChatMessage assistant(String text, List<ToolCall> toolCalls) {
        return new ChatMessage("assistant", text, toolCalls, null);
    }

    /** What the tool the model asked for with {@code call} returned, usually as JSON. */
    public static ChatMessage toolResult(ToolCall call, String result) {
        if (result == null) {
            throw new IllegalArgumentException("The tool '" + call.functionName() + "' returned null for call '" + call.id()
                    + "'. Return a text, such as {} for nothing to say");
        }
        return new ChatMessage("tool", result, List.of(), call.id());
    }

    public ChatMessage withCacheControl(CacheControl marker) {
        return new ChatMessage(role, content, toolCalls, toolCallId, marker, thinkingBlocks, attachments);
    }

    public ChatMessage withAttachments(List<Attachment> parts) {
        return new ChatMessage(role, content, toolCalls, toolCallId, cacheControl, thinkingBlocks, parts);
    }

    public boolean hasToolContent() {
        return !toolCalls.isEmpty() || toolCallId != null;
    }

    public String reasoningContent() {
        return thinkingBlocks.stream()
                .filter(block -> !block.isRedacted())
                .map(ThinkingBlock::thinking)
                .collect(Collectors.joining());
    }
}
