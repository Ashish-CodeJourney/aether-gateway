package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import java.util.List;

/** Aether's provider-neutral completion as Spring AI's response. */
final class ChatResponses {

    private ChatResponses() {
    }

    static ChatResponse from(ProviderResponse.Completion completion) {
        ChatResponseMetadata.Builder metadata = ChatResponseMetadata.builder()
                .id(textOrEmpty(completion.response().id()))
                .model(textOrEmpty(completion.response().model()))
                .keyValue(AetherMetadata.PROVIDER, completion.servedByProvider())
                .keyValue(AetherMetadata.MODEL, completion.servedModel())
                .keyValue(AetherMetadata.CACHE_HIT, completion.cacheHit())
                .keyValue(AetherMetadata.ATTEMPTS, completion.upstreamAttempts())
                .keyValue(AetherMetadata.FAILOVER_CHAIN, completion.failoverChain())
                .keyValue(AetherMetadata.IGNORED_PARAMETERS, RequestParameter.wireNames(completion.ignoredParameters()));
        if (completion.response().usage() != null) {
            metadata.usage(usage(completion.response().usage()));
        }
        return new ChatResponse(completion.response().choices().stream().map(ChatResponses::generation).toList(), metadata.build());
    }

    static org.springframework.ai.chat.metadata.Usage usage(Usage reported) {
        return new DefaultUsage(reported.promptTokens(), reported.completionTokens(), reported.totalTokens(), reported,
                (long) reported.cacheReadTokens(), (long) reported.cacheWriteTokens());
    }

    static List<AssistantMessage.ToolCall> toolCalls(List<ToolCall> calls) {
        return calls.stream()
                .map(call -> new AssistantMessage.ToolCall(call.id(), call.type(), call.functionName(), call.argumentsJson()))
                .toList();
    }

    private static Generation generation(ChatCompletionChoice choice) {
        AssistantMessage message = AssistantMessage.builder()
                .content(choice.message().content())
                .toolCalls(toolCalls(choice.message().toolCalls()))
                .build();
        return new Generation(message, ChatGenerationMetadata.builder().finishReason(choice.finishReason()).build());
    }

    private static String textOrEmpty(String text) {
        return text == null ? "" : text;
    }
}
