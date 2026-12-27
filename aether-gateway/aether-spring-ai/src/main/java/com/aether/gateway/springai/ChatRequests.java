package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ToolCall;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.stream.Stream;

/** Spring AI's prompt and options as Aether's provider-neutral request. */
final class ChatRequests {

    private ChatRequests() {
    }

    static ChatCompletionRequest from(Prompt prompt, AetherChatOptions options, boolean stream) {
        return new ChatCompletionRequest(
                options.getModel(),
                prompt.getInstructions().stream().flatMap(ChatRequests::messages).toList(),
                stream,
                options.getTemperature(),
                List.of(),
                null,
                null,
                new GenerationOptions(options.getMaxTokens(), options.getStopSequences(), options.getTopP(), options.getTopK(), options.getSeed()));
    }

    private static Stream<ChatMessage> messages(Message message) {
        return switch (message) {
            case ToolResponseMessage results -> results.getResponses().stream()
                    .map(result -> new ChatMessage("tool", textOrEmpty(result.responseData()), List.of(), result.id()));
            case AssistantMessage assistant -> Stream.of(new ChatMessage(
                    "assistant", textOrEmpty(assistant.getText()), assistant.getToolCalls().stream().map(ChatRequests::toolCall).toList(), null));
            default -> Stream.of(new ChatMessage(message.getMessageType().getValue(), textOrEmpty(message.getText())));
        };
    }

    private static ToolCall toolCall(AssistantMessage.ToolCall call) {
        return new ToolCall(call.id(), call.type(), call.name(), call.arguments());
    }

    private static String textOrEmpty(String text) {
        return text == null ? "" : text;
    }
}
