package com.aether.gateway.providers.openai.wire;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * An outbound turn. {@code content} is a plain string, or a list of
 * content parts ({@code text}, {@code image_url}, {@code file}) when the
 * turn carries attachments.
 */
public record WireRequestMessage(
        String role,
        Object content,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<WireToolCall> toolCalls,
        @JsonInclude(JsonInclude.Include.NON_NULL) String toolCallId) {
}
