package com.aether.gateway.providers.anthropic;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicContentBlock;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicRequest;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.stream.Collectors;

public final class AnthropicMessages {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    private AnthropicMessages() {
    }

    public static JsonMapper mapper() {
        return MAPPER;
    }

    public static boolean isRetryable(int status) {
        return status == 429 || status == 529 || (status >= 500 && status < 600);
    }

    public static WireAnthropicRequest toWireRequest(ChatCompletionRequest request, int maxTokens, boolean stream) {
        String system = request.messages().stream()
                .filter(m -> "system".equals(m.role()))
                .map(ChatMessage::content)
                .collect(Collectors.joining("\n"));
        return new WireAnthropicRequest(
                null,
                request.model(),
                AnthropicRequestTranslation.messages(request.messages()),
                maxTokens,
                system.isBlank() ? null : system,
                stream,
                AnthropicRequestTranslation.tools(request.tools()),
                AnthropicRequestTranslation.toolChoice(request.toolChoice()));
    }

    public static ChatCompletionResponse toDomainResponse(WireAnthropicResponse wire) {
        List<WireAnthropicContentBlock> blocks = wire.content() == null ? List.of() : wire.content();
        String text = blocks.stream()
                .filter(block -> "text".equals(block.type()))
                .map(WireAnthropicContentBlock::text)
                .collect(Collectors.joining());
        List<ToolCall> toolCalls = blocks.stream()
                .filter(block -> "tool_use".equals(block.type()))
                .map(block -> new ToolCall(block.id(), "function", block.name(), block.input() == null ? "{}" : block.input().toString()))
                .toList();
        var choice = new ChatCompletionChoice(
                0, new ChatMessage("assistant", text, toolCalls, null), mapStopReason(wire.stopReason()));
        Usage usage = Usage.of(
                wire.usage() != null && wire.usage().inputTokens() != null ? wire.usage().inputTokens() : 0,
                wire.usage() != null && wire.usage().outputTokens() != null ? wire.usage().outputTokens() : 0);
        return new ChatCompletionResponse(
                wire.id(), "chat.completion", System.currentTimeMillis() / 1000,
                wire.model(), List.of(choice), usage);
    }

    static String mapStopReason(String stopReason) {
        if (stopReason == null) {
            return null;
        }
        return switch (stopReason) {
            case "max_tokens" -> "length";
            case "tool_use" -> "tool_calls";
            default -> "stop";
        };
    }
}
