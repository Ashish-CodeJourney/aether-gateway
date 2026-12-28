package com.aether.gateway.proxy.web.anthropic;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.proxy.web.CacheControlDto;
import com.aether.gateway.proxy.web.ContentParts;
import com.aether.gateway.proxy.web.ChatCompletionRequestDto;
import com.aether.gateway.proxy.web.ChatMessageDto;
import com.aether.gateway.proxy.web.FunctionCallDto;
import com.aether.gateway.proxy.web.RequestValues;
import com.aether.gateway.proxy.web.ToolCallDto;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class AnthropicRequestTranslation {

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final Map<String, String> TOOL_CHOICE_MODES = Map.of("auto", "auto", "any", "required", "none", "none");

    private static final Set<String> TRANSLATED = Set.of("model", "system", "messages", "stream", "temperature", "tools", "tool_choice",
            "thinking", "max_tokens", "stop_sequences", "top_p", "top_k");

    private AnthropicRequestTranslation() {
    }

    public static ChatCompletionRequestDto toChatRequest(JsonNode request) {
        if (request.hasNonNull("messages") && !request.path("messages").isArray()) {
            throw new IllegalArgumentException("messages must be an array");
        }
        List<ChatMessageDto> messages = Stream.concat(
                        systemMessage(request.path("system")),
                        request.path("messages").valueStream().flatMap(AnthropicRequestTranslation::toChatMessages))
                .toList();
        return new ChatCompletionRequestDto(
                request.path("model").asString(null),
                messages,
                request.path("stream").asBoolean(false),
                RequestValues.number(request, "temperature"),
                request.path("tools").valueStream().map(AnthropicRequestTranslation::toFunctionTool).toList(),
                null,
                toolChoice(request.path("tool_choice")),
                request.hasNonNull("thinking") ? request.get("thinking") : null,
                null,
                RequestValues.wholeNumber(request, "max_tokens"),
                null,
                request.hasNonNull("stop_sequences") ? request.get("stop_sequences") : null,
                RequestValues.number(request, "top_p"),
                RequestValues.wholeNumber(request, "top_k"),
                null)
                .withParallelToolCalls(parallelToolCalls(request.path("tool_choice")))
                .withOtherFields(request.propertyStream()
                        .filter(field -> !TRANSLATED.contains(field.getKey()))
                        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
    }

    private static Boolean parallelToolCalls(JsonNode toolChoice) {
        Boolean disabled = RequestValues.flag(toolChoice, "disable_parallel_tool_use");
        return disabled == null ? null : !disabled;
    }

    private static Stream<ChatMessageDto> systemMessage(JsonNode system) {
        if (system.isMissingNode() || system.isNull()) {
            return Stream.empty();
        }
        return Stream.of(withCacheControl(new ChatMessageDto("system", text(system)), lastMarker(system)));
    }

    private static Stream<ChatMessageDto> toChatMessages(JsonNode message) {
        String role = RequestValues.requiredText(message, "role", "messages.role");
        JsonNode content = message.path("content");
        if (!content.isArray()) {
            return Stream.of(new ChatMessageDto(role, RequestValues.requiredText(message, "content", "messages.content")));
        }
        if ("assistant".equals(role)) {
            return Stream.of(assistantMessage(content));
        }
        Stream<ChatMessageDto> toolResults = blocksOfType(content, "tool_result")
                .map(block -> withCacheControl(
                        new ChatMessageDto("tool", text(block.path("content")), null, RequestValues.requiredText(block, "tool_use_id", "tool_result.tool_use_id")),
                        marker(block)));
        List<JsonNode> textBlocks = blocksOfType(content, "text").toList();
        List<Attachment> attachments = ContentParts.attachments(content);
        Stream<ChatMessageDto> userText = textBlocks.isEmpty() && attachments.isEmpty()
                ? Stream.empty()
                : Stream.of(withCacheControl(
                        new ChatMessageDto(role, joinText(textBlocks.stream())).withAttachments(attachments), lastMarker(content)));
        return Stream.concat(toolResults, userText);
    }

    private static ChatMessageDto assistantMessage(JsonNode content) {
        List<ToolCallDto> toolCalls = blocksOfType(content, "tool_use")
                .map(block -> new ToolCallDto(null, RequestValues.requiredText(block, "id", "tool_use.id"), "function",
                        new FunctionCallDto(RequestValues.requiredText(block, "name", "tool_use.name"), block.path("input").toString())))
                .toList();
        List<JsonNode> textBlocks = blocksOfType(content, "text").toList();
        String text = textBlocks.isEmpty() ? null : joinText(textBlocks.stream());
        return new ChatMessageDto("assistant", text, toolCalls, null);
    }

    private static ChatMessageDto withCacheControl(ChatMessageDto message, CacheControlDto marker) {
        if (marker == null) {
            return message;
        }
        return new ChatMessageDto(message.role(), message.content(), message.toolCalls(), message.toolCallId(),
                marker, message.reasoningContent(), message.thinkingBlocks(), message.attachments());
    }

    private static CacheControlDto lastMarker(JsonNode content) {
        if (!content.isArray()) {
            return null;
        }
        return content.valueStream()
                .map(AnthropicRequestTranslation::marker)
                .filter(Objects::nonNull)
                .reduce((first, second) -> second)
                .orElse(null);
    }

    private static CacheControlDto marker(JsonNode block) {
        JsonNode marker = block.path("cache_control");
        if (!marker.isObject()) {
            return null;
        }
        return new CacheControlDto(marker.path("type").asString(null), marker.path("ttl").asString(null));
    }

    private static String text(JsonNode content) {
        return content.isArray() ? joinText(blocksOfType(content, "text")) : content.asString("");
    }

    private static String joinText(Stream<JsonNode> textBlocks) {
        return textBlocks.map(block -> block.path("text").asString("")).collect(Collectors.joining("\n"));
    }

    private static Stream<JsonNode> blocksOfType(JsonNode content, String type) {
        return content.valueStream().filter(block -> type.equals(block.path("type").asString(null)));
    }

    private static JsonNode toFunctionTool(JsonNode tool) {
        ObjectNode function = NODES.objectNode().put("name", RequestValues.requiredText(tool, "name", "tools.name"));
        if (tool.has("description")) {
            function.set("description", tool.get("description"));
        }
        function.set("parameters", tool.path("input_schema"));
        ObjectNode functionTool = NODES.objectNode().put("type", "function");
        functionTool.set("function", function);
        if (tool.path("cache_control").isObject()) {
            functionTool.set("cache_control", tool.get("cache_control"));
        }
        return functionTool;
    }

    private static JsonNode toolChoice(JsonNode choice) {
        String type = choice.path("type").asString(null);
        if (type == null) {
            return null;
        }
        if ("tool".equals(type)) {
            ObjectNode named = NODES.objectNode().put("type", "function");
            named.set("function", NODES.objectNode().put("name", RequestValues.requiredText(choice, "name", "tool_choice.name")));
            return named;
        }
        return NODES.stringNode(TOOL_CHOICE_MODES.getOrDefault(type, type));
    }
}
