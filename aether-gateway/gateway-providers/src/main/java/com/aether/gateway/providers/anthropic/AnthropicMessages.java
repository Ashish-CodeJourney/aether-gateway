package com.aether.gateway.providers.anthropic;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicContentBlock;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicRequest;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicResponse;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicUsage;
import com.aether.gateway.providers.anthropic.wire.WireThinking;
import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;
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
        return toWireRequest(request, maxTokens, 0, stream);
    }

    public static WireAnthropicRequest toWireRequest(
            ChatCompletionRequest request, int maxTokens, int autoCacheSystemMinChars, boolean stream) {
        ThinkingConfig thinking = request.thinking();
        GenerationOptions options = request.options();
        int outputTokens = options.maxTokens() != null ? options.maxTokens() : maxTokens;
        return new WireAnthropicRequest(
                null,
                request.model(),
                AnthropicRequestTranslation.messages(request.messages()),
                thinking == null ? outputTokens : outputTokens + thinking.budgetTokens(),
                AnthropicRequestTranslation.system(request.messages(), autoCacheSystemMinChars),
                stream,
                AnthropicRequestTranslation.tools(request.tools()),
                AnthropicRequestTranslation.toolChoice(request.toolChoice()),
                thinking == null ? null : WireThinking.enabled(thinking.budgetTokens()),
                thinking == null ? request.temperature() : null,
                options.stop().isEmpty() ? null : options.stop(),
                options.topP(),
                thinking == null ? options.topK() : null);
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
        List<ThinkingBlock> thinking = blocks.stream()
                .flatMap(block -> toThinkingBlock(block).stream())
                .toList();
        var choice = new ChatCompletionChoice(
                0, new ChatMessage("assistant", text, toolCalls, null, null, thinking), mapStopReason(wire.stopReason()));
        Usage usage = (wire.usage() == null ? WireAnthropicUsage.NONE : wire.usage()).toUsage();
        return new ChatCompletionResponse(
                wire.id(), "chat.completion", System.currentTimeMillis() / 1000,
                wire.model(), List.of(choice), usage);
    }

    private static Optional<ThinkingBlock> toThinkingBlock(WireAnthropicContentBlock block) {
        return switch (block.type()) {
            case "thinking" -> Optional.of(ThinkingBlock.thinking(block.thinking(), block.signature()));
            case "redacted_thinking" -> Optional.of(ThinkingBlock.redacted(block.data()));
            default -> Optional.empty();
        };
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
