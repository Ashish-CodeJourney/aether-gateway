package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import java.util.List;
import java.util.stream.IntStream;

/** A Spring AI answer in the form a cassette keeps, and back: its text, tool calls, finish reason, usage, id and model. */
final class RecordedAnswers {

    private RecordedAnswers() {
    }

    static ProviderResponse.Completion completion(ChatResponse answer) {
        List<Generation> generations = answer.getResults();
        return new ProviderResponse.Completion(new ChatCompletionResponse(
                answer.getMetadata().getId(), "chat.completion", 0, answer.getMetadata().getModel(),
                IntStream.range(0, generations.size()).mapToObj(index -> choice(index, generations.get(index))).toList(),
                usage(answer.getMetadata().getUsage())));
    }

    static ChatResponse response(ProviderResponse recorded) {
        if (!(recorded instanceof ProviderResponse.Completion completion)) {
            throw new IllegalStateException("This cassette holds a provider's failure, which a chat model cannot replay. "
                    + "It was recorded with another annotation; record it again with @SpringAiCassettes.");
        }
        ChatCompletionResponse response = completion.response();
        return new ChatResponse(
                response.choices().stream().map(choice -> generation(choice.message().content(),
                        choice.message().toolCalls().stream().map(RecordedAnswers::toolCall).toList(), choice.finishReason())).toList(),
                metadata(response.id(), response.usage()).model(textOrEmpty(response.model())).build());
    }

    /** No piece is marked as the last: Spring AI does not say which one is, and the cassette notes that the stream completed. */
    static StreamChunk chunk(int number, ChatResponse piece) {
        if (piece.getResults().size() > 1) {
            throw new IllegalStateException("A stream with several answers side by side cannot be recorded; ask for one.");
        }
        AssistantMessage message = piece.getResult() == null ? new AssistantMessage("") : piece.getResult().getOutput();
        String finishReason = piece.getResult() == null ? null : finishReason(piece.getResult());
        List<AssistantMessage.ToolCall> calls = message.getToolCalls();
        return new StreamChunk(piece.getMetadata().getId(), number, textOrEmpty(message.getText()), false,
                IntStream.range(0, calls.size())
                        .mapToObj(index -> new ToolCallDelta(index, calls.get(index).id(), calls.get(index).name(), calls.get(index).arguments()))
                        .toList(),
                finishReason, usage(piece.getMetadata().getUsage()));
    }

    static ChatResponse response(StreamChunk recorded) {
        return new ChatResponse(
                List.of(generation(recorded.deltaContent(), recorded.toolCallDeltas().stream()
                        .map(call -> new AssistantMessage.ToolCall(textOrEmpty(call.id()), "function", textOrEmpty(call.functionName()),
                                textOrEmpty(call.argumentsFragment())))
                        .toList(), recorded.finishReason())),
                metadata(recorded.id(), recorded.usage()).build());
    }

    private static ChatCompletionChoice choice(int index, Generation generation) {
        AssistantMessage message = generation.getOutput();
        return new ChatCompletionChoice(index, new ChatMessage("assistant", textOrEmpty(message.getText()),
                message.getToolCalls().stream().map(call -> new ToolCall(call.id(), call.type(), call.name(), call.arguments())).toList(), null),
                finishReason(generation));
    }

    private static Generation generation(String text, List<AssistantMessage.ToolCall> calls, String finishReason) {
        return new Generation(AssistantMessage.builder().content(textOrEmpty(text)).toolCalls(calls).build(),
                finishReason == null ? ChatGenerationMetadata.NULL : ChatGenerationMetadata.builder().finishReason(finishReason).build());
    }

    private static AssistantMessage.ToolCall toolCall(ToolCall call) {
        return new AssistantMessage.ToolCall(textOrEmpty(call.id()), call.type(), call.functionName(), call.argumentsJson());
    }

    private static ChatResponseMetadata.Builder metadata(String id, Usage usage) {
        ChatResponseMetadata.Builder metadata = ChatResponseMetadata.builder().id(textOrEmpty(id));
        return usage == null ? metadata : metadata.usage(new DefaultUsage(usage.promptTokens(), usage.completionTokens(), usage.totalTokens(), usage,
                (long) usage.cacheReadTokens(), (long) usage.cacheWriteTokens()));
    }

    private static Usage usage(org.springframework.ai.chat.metadata.Usage reported) {
        if (reported == null || reported.getTotalTokens() == null || reported.getTotalTokens() == 0) {
            return null;
        }
        return new Usage(reported.getPromptTokens(), reported.getCompletionTokens(), reported.getTotalTokens(),
                tokens(reported.getCacheWriteInputTokens()), tokens(reported.getCacheReadInputTokens()));
    }

    private static int tokens(Long count) {
        return count == null ? 0 : count.intValue();
    }

    private static String finishReason(Generation generation) {
        String reason = generation.getMetadata().getFinishReason();
        return reason == null || reason.isBlank() ? null : reason;
    }

    private static String textOrEmpty(String text) {
        return text == null ? "" : text;
    }
}
