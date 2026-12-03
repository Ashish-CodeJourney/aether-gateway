package com.aether.gateway.proxy.web.responses;

import com.aether.gateway.proxy.web.ChatCompletionResponseDto;
import com.aether.gateway.proxy.web.ChatMessageDto;
import com.aether.gateway.proxy.web.ChoiceDto;
import com.aether.gateway.proxy.web.ErrorEnvelopeDto;
import com.aether.gateway.proxy.web.ToolCallDto;
import com.aether.gateway.proxy.web.UsageDto;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class ResponsesResponseTranslation {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<Integer, String> ERROR_TYPES = Map.of(
            400, "invalid_request_error",
            401, "authentication_error",
            403, "permission_error",
            404, "not_found_error",
            429, "rate_limit_error");

    private ResponsesResponseTranslation() {
    }

    public static ObjectNode toResponse(ChatCompletionResponseDto completion) {
        ChoiceDto choice = completion.choices().getFirst();
        ObjectNode response = envelope("resp_" + completion.id(), completion.created(), completion.model(),
                "length".equals(choice.finishReason()) ? "incomplete" : "completed");
        if ("length".equals(choice.finishReason())) {
            response.putObject("incomplete_details").put("reason", "max_output_tokens");
        }
        ArrayNode output = response.putArray("output");
        messageItem(completion.id(), choice.message()).ifPresent(output::add);
        toolCalls(choice.message()).stream().map(ResponsesResponseTranslation::functionCallItem).forEach(output::add);
        response.put("output_text", text(choice.message()));
        response.set("usage", usage(completion.usage()));
        return response;
    }

    public static ObjectNode toError(ErrorEnvelopeDto envelope) {
        ObjectNode body = JSON.createObjectNode();
        body.putObject("error")
                .put("message", envelope.detail())
                .put("type", errorType(envelope.status()))
                .put("code", envelope.title())
                .putNull("param");
        return body;
    }

    static String errorType(int status) {
        return ERROR_TYPES.getOrDefault(status, status >= 500 ? "server_error" : "invalid_request_error");
    }

    static ObjectNode envelope(String id, long createdAt, String model, String status) {
        return JSON.createObjectNode()
                .put("id", id)
                .put("object", "response")
                .put("created_at", createdAt)
                .put("status", status)
                .put("model", model);
    }

    static ObjectNode messageItem(String id, String text, String status) {
        ObjectNode item = JSON.createObjectNode()
                .put("type", "message")
                .put("id", id)
                .put("status", status)
                .put("role", "assistant");
        item.putArray("content").add(outputText(text));
        return item;
    }

    static ObjectNode outputText(String text) {
        ObjectNode part = JSON.createObjectNode().put("type", "output_text").put("text", text);
        part.putArray("annotations");
        return part;
    }

    static ObjectNode functionCallItem(String id, String callId, String name, String arguments, String status) {
        return JSON.createObjectNode()
                .put("type", "function_call")
                .put("id", id)
                .put("call_id", callId)
                .put("name", name)
                .put("arguments", arguments)
                .put("status", status);
    }

    static ObjectNode usage(UsageDto usage) {
        ObjectNode node = JSON.createObjectNode()
                .put("input_tokens", usage == null ? 0 : usage.promptTokens())
                .put("output_tokens", usage == null ? 0 : usage.completionTokens())
                .put("total_tokens", usage == null ? 0 : usage.totalTokens());
        node.putObject("input_tokens_details")
                .put("cached_tokens", usage == null || usage.promptTokensDetails() == null ? 0 : usage.promptTokensDetails().cachedTokens());
        node.putObject("output_tokens_details").put("reasoning_tokens", 0);
        return node;
    }

    private static Optional<ObjectNode> messageItem(String completionId, ChatMessageDto message) {
        String text = text(message);
        return text.isEmpty() ? Optional.empty() : Optional.of(messageItem("msg_" + completionId, text, "completed"));
    }

    private static ObjectNode functionCallItem(ToolCallDto call) {
        return functionCallItem("fc_" + call.id(), call.id(), call.function().name(), call.function().arguments(), "completed");
    }

    private static List<ToolCallDto> toolCalls(ChatMessageDto message) {
        return message == null || message.toolCalls() == null ? List.of() : message.toolCalls();
    }

    private static String text(ChatMessageDto message) {
        return message == null || message.content() == null ? "" : message.content();
    }
}
