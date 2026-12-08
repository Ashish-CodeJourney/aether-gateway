package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.Attachment;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * {@code content} is always written, as null on a tool-call-only assistant
 * turn, matching OpenAI's own responses. Inbound, it may also be an array
 * of text content parts, flattened to one string; the last part's
 * {@code cache_control} marks the whole message when the message has none
 * of its own. Image and document parts become {@code attachments}, which
 * are read inbound only and never written back to a client.
 */
public record ChatMessageDto(
        String role,
        String content,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ToolCallDto> toolCalls,
        @JsonInclude(JsonInclude.Include.NON_NULL) String toolCallId,
        @JsonInclude(JsonInclude.Include.NON_NULL) CacheControlDto cacheControl,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) String reasoningContent,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ThinkingBlockDto> thinkingBlocks,
        @JsonIgnore List<Attachment> attachments) {

    public ChatMessageDto {
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }

    public ChatMessageDto(
            String role, String content, List<ToolCallDto> toolCalls, String toolCallId, CacheControlDto cacheControl,
            String reasoningContent, List<ThinkingBlockDto> thinkingBlocks) {
        this(role, content, toolCalls, toolCallId, cacheControl, reasoningContent, thinkingBlocks, List.of());
    }

    public ChatMessageDto(String role, String content, List<ToolCallDto> toolCalls, String toolCallId) {
        this(role, content, toolCalls, toolCallId, null, null, null);
    }

    public ChatMessageDto withAttachments(List<Attachment> parts) {
        return new ChatMessageDto(role, content, toolCalls, toolCallId, cacheControl, reasoningContent, thinkingBlocks, parts);
    }

    public ChatMessageDto(String role, String content) {
        this(role, content, null, null);
    }

    @JsonCreator
    static ChatMessageDto fromJson(
            String role,
            JsonNode content,
            List<ToolCallDto> toolCalls,
            String toolCallId,
            CacheControlDto cacheControl,
            String reasoningContent,
            List<ThinkingBlockDto> thinkingBlocks) {
        return new ChatMessageDto(
                role, contentText(content), toolCalls, toolCallId,
                cacheControl != null ? cacheControl : lastPartMarker(content), reasoningContent, thinkingBlocks,
                ContentParts.attachments(content));
    }

    private static String contentText(JsonNode content) {
        if (content == null || content.isNull()) {
            return null;
        }
        if (!content.isArray()) {
            return content.asString();
        }
        return parts(content).stream()
                .map(part -> part.path("text").asString(""))
                .collect(Collectors.joining());
    }

    private static CacheControlDto lastPartMarker(JsonNode content) {
        if (content == null || !content.isArray()) {
            return null;
        }
        return parts(content).stream()
                .map(part -> part.get("cache_control"))
                .filter(Objects::nonNull)
                .map(marker -> new CacheControlDto(marker.path("type").asString(null), marker.path("ttl").asString(null)))
                .reduce((first, second) -> second)
                .orElse(null);
    }

    private static List<JsonNode> parts(JsonNode content) {
        return StreamSupport.stream(content.spliterator(), false).toList();
    }
}
