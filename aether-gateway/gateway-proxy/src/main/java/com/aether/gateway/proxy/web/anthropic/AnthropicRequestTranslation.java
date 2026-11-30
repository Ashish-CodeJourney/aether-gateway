package com.aether.gateway.proxy.web.anthropic;

import com.aether.gateway.proxy.web.ChatCompletionRequestDto;
import com.aether.gateway.proxy.web.ChatMessageDto;
import com.aether.gateway.proxy.web.FunctionCallDto;
import com.aether.gateway.proxy.web.ToolCallDto;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class AnthropicRequestTranslation {

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final Map<String, String> TOOL_CHOICE_MODES = Map.of("auto", "auto", "any", "required", "none", "none");

    private AnthropicRequestTranslation() {
    }

    public static ChatCompletionRequestDto toChatRequest(JsonNode request) {
        List<ChatMessageDto> messages = Stream.concat(
                        systemMessage(request.path("system")),
                        request.path("messages").valueStream().flatMap(AnthropicRequestTranslation::toChatMessages))
                .toList();
        Double temperature = request.path("temperature").isNumber() ? request.path("temperature").asDouble() : null;
        return new ChatCompletionRequestDto(
                request.path("model").asString(null),
                messages,
                request.path("stream").asBoolean(false),
                temperature,
                request.path("tools").valueStream().map(AnthropicRequestTranslation::toFunctionTool).toList(),
                null,
                toolChoice(request.path("tool_choice")));
    }

    private static Stream<ChatMessageDto> systemMessage(JsonNode system) {
        if (system.isMissingNode() || system.isNull()) {
            return Stream.empty();
        }
        return Stream.of(new ChatMessageDto("system", text(system)));
    }

    private static Stream<ChatMessageDto> toChatMessages(JsonNode message) {
        String role = message.path("role").asString();
        JsonNode content = message.path("content");
        if (!content.isArray()) {
            return Stream.of(new ChatMessageDto(role, content.asString()));
        }
        if ("assistant".equals(role)) {
            return Stream.of(assistantMessage(content));
        }
        Stream<ChatMessageDto> toolResults = blocksOfType(content, "tool_result")
                .map(block -> new ChatMessageDto("tool", text(block.path("content")), null, block.path("tool_use_id").asString()));
        List<JsonNode> textBlocks = blocksOfType(content, "text").toList();
        Stream<ChatMessageDto> userText = textBlocks.isEmpty()
                ? Stream.empty()
                : Stream.of(new ChatMessageDto(role, joinText(textBlocks.stream())));
        return Stream.concat(toolResults, userText);
    }

    private static ChatMessageDto assistantMessage(JsonNode content) {
        List<ToolCallDto> toolCalls = blocksOfType(content, "tool_use")
                .map(block -> new ToolCallDto(null, block.path("id").asString(), "function",
                        new FunctionCallDto(block.path("name").asString(), block.path("input").toString())))
                .toList();
        List<JsonNode> textBlocks = blocksOfType(content, "text").toList();
        String text = textBlocks.isEmpty() ? null : joinText(textBlocks.stream());
        return new ChatMessageDto("assistant", text, toolCalls, null);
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
        ObjectNode function = NODES.objectNode().put("name", tool.path("name").asString());
        if (tool.has("description")) {
            function.set("description", tool.get("description"));
        }
        function.set("parameters", tool.path("input_schema"));
        ObjectNode functionTool = NODES.objectNode().put("type", "function");
        functionTool.set("function", function);
        return functionTool;
    }

    private static JsonNode toolChoice(JsonNode choice) {
        String type = choice.path("type").asString(null);
        if (type == null) {
            return null;
        }
        if ("tool".equals(type)) {
            ObjectNode named = NODES.objectNode().put("type", "function");
            named.set("function", NODES.objectNode().put("name", choice.path("name").asString()));
            return named;
        }
        return NODES.stringNode(TOOL_CHOICE_MODES.getOrDefault(type, type));
    }
}
