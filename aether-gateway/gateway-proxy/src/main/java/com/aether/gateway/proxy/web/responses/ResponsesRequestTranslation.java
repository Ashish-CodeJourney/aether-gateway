package com.aether.gateway.proxy.web.responses;

import com.aether.gateway.proxy.web.ContentParts;
import com.aether.gateway.proxy.web.ChatCompletionRequestDto;
import com.aether.gateway.proxy.web.ChatMessageDto;
import com.aether.gateway.proxy.web.FunctionCallDto;
import com.aether.gateway.proxy.web.RequestValues;
import com.aether.gateway.proxy.web.ToolCallDto;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class ResponsesRequestTranslation {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Set<String> TRANSLATED = Set.of("model", "instructions", "input", "stream", "temperature", "tools", "tool_choice",
            "reasoning", "max_output_tokens", "top_p", "text", "parallel_tool_calls", "store", "previous_response_id");

    private ResponsesRequestTranslation() {
    }

    public static ChatCompletionRequestDto toChatRequest(JsonNode request) {
        refuseUnsupported(request);
        List<ChatMessageDto> messages = Stream.concat(
                        instructions(request.path("instructions")),
                        input(request.path("input")).stream())
                .toList();
        return new ChatCompletionRequestDto(
                request.path("model").asString(null),
                messages,
                request.path("stream").asBoolean(false),
                RequestValues.number(request, "temperature"),
                request.path("tools").valueStream().map(ResponsesRequestTranslation::toChatTool).toList(),
                null,
                toolChoice(request.path("tool_choice")),
                null,
                effort(request.path("reasoning").path("effort")),
                RequestValues.wholeNumber(request, "max_output_tokens"),
                null,
                null,
                RequestValues.number(request, "top_p"),
                null,
                null,
                responseFormat(request.path("text").path("format")))
                .withParallelToolCalls(RequestValues.flag(request, "parallel_tool_calls"))
                .withOtherFields(otherFields(request));
    }

    /** Fields the translation has no use for, those inside {@code reasoning} and {@code text} under their full path. */
    private static Map<String, JsonNode> otherFields(JsonNode request) {
        return Stream.of(
                        request.propertyStream().filter(field -> !TRANSLATED.contains(field.getKey())),
                        nested(request, "reasoning", "effort"),
                        nested(request, "text", "format"))
                .flatMap(fields -> fields)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (first, second) -> first.isNull() || first.isEmpty() ? second : first));
    }

    private static Stream<Map.Entry<String, JsonNode>> nested(JsonNode request, String parent, String translated) {
        JsonNode value = request.path(parent);
        if (!value.isMissingNode() && !value.isObject()) {
            return Stream.of(Map.entry(parent, value));
        }
        return value.propertyStream()
                .filter(field -> !translated.equals(field.getKey()))
                .map(field -> Map.entry(parent + "." + field.getKey(), field.getValue()));
    }

    private static JsonNode responseFormat(JsonNode format) {
        String type = format.path("type").asString("text");
        return switch (type) {
            case "text" -> null;
            case "json_object" -> JSON.createObjectNode().put("type", "json_object");
            case "json_schema" -> {
                ObjectNode chatFormat = JSON.createObjectNode().put("type", "json_schema");
                ObjectNode schema = chatFormat.putObject("json_schema")
                        .put("name", format.path("name").asString("response"))
                        .put("strict", format.path("strict").asBoolean(false));
                schema.set("schema", format.path("schema"));
                yield chatFormat;
            }
            default -> throw new IllegalArgumentException("text.format.type must be text, json_object or json_schema (got " + type + ")");
        };
    }

    private static void refuseUnsupported(JsonNode request) {
        if (request.hasNonNull("previous_response_id")) {
            throw new IllegalArgumentException("previous_response_id is not supported: the gateway does not store responses; "
                    + "send the whole conversation in input instead");
        }
        if (request.path("store").asBoolean(false)) {
            throw new IllegalArgumentException("store: true is not supported: the gateway does not store responses");
        }
        request.path("tools").valueStream()
                .map(tool -> tool.path("type").asString(""))
                .filter(type -> !"function".equals(type))
                .findFirst()
                .ifPresent(type -> {
                    throw new IllegalArgumentException("Hosted tool type '" + type + "' is not supported; only function tools are");
                });
    }

    private static String effort(JsonNode effort) {
        if (effort.isMissingNode() || effort.isNull()) {
            return null;
        }
        if (!effort.isString()) {
            throw new IllegalArgumentException("reasoning.effort must be a string");
        }
        return effort.asString();
    }

    private static Stream<ChatMessageDto> instructions(JsonNode instructions) {
        return instructions.isString() ? Stream.of(new ChatMessageDto("system", instructions.asString())) : Stream.empty();
    }

    private static List<ChatMessageDto> input(JsonNode input) {
        if (input.isString()) {
            return List.of(new ChatMessageDto("user", input.asString()));
        }
        return input.valueStream().reduce(List.<ChatMessageDto>of(), ResponsesRequestTranslation::append, (a, b) -> b);
    }

    private static List<ChatMessageDto> append(List<ChatMessageDto> messages, JsonNode item) {
        String type = item.path("type").asString("message");
        return switch (type) {
            case "function_call" -> appendFunctionCall(messages, item);
            case "function_call_output" -> plus(messages, new ChatMessageDto(
                    "tool", item.path("output").asString(""), null, item.path("call_id").asString(null)));
            case "message" -> plus(messages, new ChatMessageDto(role(item.path("role").asString("user")), text(item.path("content")))
                    .withAttachments(ContentParts.attachments(item.path("content"))));
            default -> throw new IllegalArgumentException("Input item type '" + type + "' is not supported");
        };
    }

    private static List<ChatMessageDto> appendFunctionCall(List<ChatMessageDto> messages, JsonNode item) {
        var call = new ToolCallDto(null, item.path("call_id").asString(null), "function",
                new FunctionCallDto(item.path("name").asString(null), item.path("arguments").asString("{}")));
        ChatMessageDto last = messages.isEmpty() ? null : messages.getLast();
        if (last != null && "assistant".equals(last.role()) && last.toolCalls() != null && !last.toolCalls().isEmpty()) {
            List<ToolCallDto> calls = Stream.concat(last.toolCalls().stream(), Stream.of(call)).toList();
            return plus(messages.subList(0, messages.size() - 1), new ChatMessageDto("assistant", last.content(), calls, null));
        }
        return plus(messages, new ChatMessageDto("assistant", "", List.of(call), null));
    }

    private static List<ChatMessageDto> plus(List<ChatMessageDto> messages, ChatMessageDto message) {
        return Stream.concat(messages.stream(), Stream.of(message)).toList();
    }

    private static String role(String role) {
        return "developer".equals(role) ? "system" : role;
    }

    private static String text(JsonNode content) {
        if (content.isString()) {
            return content.asString();
        }
        return content.valueStream()
                .filter(part -> part.has("text"))
                .map(part -> part.path("text").asString(""))
                .collect(Collectors.joining());
    }

    private static JsonNode toChatTool(JsonNode tool) {
        ObjectNode function = JSON.createObjectNode().put("name", tool.path("name").asString(null));
        if (tool.has("description")) {
            function.put("description", tool.path("description").asString());
        }
        if (tool.has("parameters")) {
            function.set("parameters", tool.get("parameters"));
        }
        if (tool.has("strict")) {
            function.put("strict", tool.path("strict").asBoolean());
        }
        ObjectNode chatTool = JSON.createObjectNode().put("type", "function");
        chatTool.set("function", function);
        return chatTool;
    }

    private static JsonNode toolChoice(JsonNode choice) {
        if (choice.isMissingNode() || choice.isNull()) {
            return null;
        }
        if (choice.isString()) {
            return choice;
        }
        ObjectNode translated = JSON.createObjectNode().put("type", "function");
        translated.putObject("function").put("name", choice.path("name").asString(null));
        return translated;
    }
}
