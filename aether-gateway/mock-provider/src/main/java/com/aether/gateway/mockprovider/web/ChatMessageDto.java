package com.aether.gateway.mockprovider.web;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Inbound {@code content} may be an array of parts: text parts are joined,
 * image and file parts are only counted, so a test can see they arrived.
 */
public record ChatMessageDto(
        String role,
        String content,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ToolCallDto> toolCalls,
        @JsonInclude(JsonInclude.Include.NON_NULL) String toolCallId,
        @JsonIgnore int attachmentCount) {

    private static final Set<String> ATTACHMENT_PART_TYPES = Set.of("image_url", "file");

    public ChatMessageDto(String role, String content, List<ToolCallDto> toolCalls, String toolCallId) {
        this(role, content, toolCalls, toolCallId, 0);
    }

    public ChatMessageDto(String role, String content) {
        this(role, content, null, null);
    }

    @JsonCreator
    static ChatMessageDto fromJson(String role, JsonNode content, List<ToolCallDto> toolCalls, String toolCallId) {
        if (content == null || content.isNull()) {
            return new ChatMessageDto(role, null, toolCalls, toolCallId, 0);
        }
        if (!content.isArray()) {
            return new ChatMessageDto(role, content.asString(), toolCalls, toolCallId, 0);
        }
        String text = content.valueStream()
                .filter(part -> "text".equals(part.path("type").asString("")))
                .map(part -> part.path("text").asString(""))
                .collect(Collectors.joining());
        int attachments = (int) content.valueStream()
                .filter(part -> ATTACHMENT_PART_TYPES.contains(part.path("type").asString("")))
                .count();
        return new ChatMessageDto(role, text, toolCalls, toolCallId, attachments);
    }
}
