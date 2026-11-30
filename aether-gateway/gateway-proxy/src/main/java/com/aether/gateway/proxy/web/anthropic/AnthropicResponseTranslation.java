package com.aether.gateway.proxy.web.anthropic;

import com.aether.gateway.proxy.web.ChatCompletionResponseDto;
import com.aether.gateway.proxy.web.ChatMessageDto;
import com.aether.gateway.proxy.web.ChoiceDto;
import com.aether.gateway.proxy.web.ErrorEnvelopeDto;
import com.aether.gateway.proxy.web.ToolCallDto;
import com.aether.gateway.proxy.web.UsageDto;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

public final class AnthropicResponseTranslation {

    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final Map<String, String> STOP_REASONS = Map.of("length", "max_tokens", "tool_calls", "tool_use");
    private static final Map<Integer, String> ERROR_TYPES = Map.of(
            401, "authentication_error",
            403, "permission_error",
            404, "not_found_error",
            413, "request_too_large",
            429, "rate_limit_error",
            503, "overloaded_error",
            529, "overloaded_error");

    private AnthropicResponseTranslation() {
    }

    public static AnthropicMessageDto toMessage(ChatCompletionResponseDto completion) {
        ChoiceDto choice = completion.choices().getFirst();
        UsageDto usage = completion.usage();
        return new AnthropicMessageDto(
                "msg_" + completion.id(),
                "message",
                "assistant",
                completion.model(),
                contentBlocks(choice.message()),
                stopReason(choice.finishReason()),
                null,
                new AnthropicUsageDto(usage == null ? 0 : usage.promptTokens(), usage == null ? 0 : usage.completionTokens()));
    }

    public static String stopReason(String finishReason) {
        return finishReason == null ? "end_turn" : STOP_REASONS.getOrDefault(finishReason, "end_turn");
    }

    public static AnthropicErrorDto toError(ErrorEnvelopeDto envelope) {
        return AnthropicErrorDto.of(errorType(envelope.status()), envelope.detail());
    }

    public static String errorType(int status) {
        if (ERROR_TYPES.containsKey(status)) {
            return ERROR_TYPES.get(status);
        }
        return status >= 500 ? "api_error" : "invalid_request_error";
    }

    public static JsonNode parseArguments(String arguments) {
        return arguments == null || arguments.isBlank() ? JSON.createObjectNode() : JSON.readTree(arguments);
    }

    private static List<AnthropicContentBlockDto> contentBlocks(ChatMessageDto message) {
        Stream<AnthropicContentBlockDto> text = message.content() == null || message.content().isEmpty()
                ? Stream.empty()
                : Stream.of(AnthropicContentBlockDto.text(message.content()));
        List<ToolCallDto> toolCalls = message.toolCalls() == null ? List.of() : message.toolCalls();
        Stream<AnthropicContentBlockDto> toolUses = toolCalls.stream()
                .map(call -> AnthropicContentBlockDto.toolUse(call.id(), call.function().name(), parseArguments(call.function().arguments())));
        return Stream.concat(text, toolUses).toList();
    }
}
