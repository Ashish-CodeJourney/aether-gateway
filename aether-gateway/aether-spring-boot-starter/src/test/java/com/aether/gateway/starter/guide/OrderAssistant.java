package com.aether.gateway.starter.guide;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.StreamCollector;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import org.springframework.stereotype.Service;

import java.util.function.Consumer;
import java.util.function.Function;

@Service
class OrderAssistant {

    private static final int MAX_TOOL_ROUNDS = 5;

    private final ChatCompletionUseCase chat;
    private final ChatStreamUseCase chatStream;
    private final Orders orders;

    OrderAssistant(ChatCompletionUseCase chat, ChatStreamUseCase chatStream, Orders orders) {
        this.chat = chat;
        this.chatStream = chatStream;
        this.orders = orders;
    }

    String ask(String question) {
        return converse(requestFor(question), chat::complete, MAX_TOOL_ROUNDS);
    }

    String askStreamed(String question, Consumer<String> onText) {
        StreamCollector collector = StreamCollector.onText(onText);
        return converse(requestFor(question), request -> collector.collect(chatStream.stream(request)), MAX_TOOL_ROUNDS);
    }

    private static ChatCompletionRequest requestFor(String question) {
        return ChatCompletionRequest.builder("smart")
                .system("Answer questions about orders. Look the order up, never guess.")
                .user(question)
                .tool("lookup_order", "Look up the status of an order by its id", """
                        {"type": "object", "properties": {"id": {"type": "string"}}, "required": ["id"]}""")
                .build();
    }

    private String converse(ChatCompletionRequest request, Function<ChatCompletionRequest, ProviderResponse> model, int roundsLeft) {
        ProviderResponse.Completion answer = switch (model.apply(request)) {
            case ProviderResponse.Completion completion -> completion;
            case ProviderResponse.ProviderError error -> throw new IllegalStateException(error.errorCode() + ": " + error.message());
            case ProviderResponse.StreamChunk chunk -> throw new IllegalStateException("only a stream has chunks");
        };
        if (answer.message().toolCalls().isEmpty()) {
            return answer.message().content();
        }
        if (roundsLeft == 0) {
            throw new IllegalStateException("The model keeps asking for tools");
        }
        ChatCompletionRequest withResults = request.toBuilder().toolResults(answer.message(), this::run).build();
        return converse(withResults, model, roundsLeft - 1);
    }

    /** The result goes back to the model as JSON; so does a problem, which the model can explain or correct. */
    private String run(ToolCall call) {
        return switch (call.functionName()) {
            case "lookup_order" -> orders.lookUp(call.argumentsJson());
            default -> "{\"error\": \"unknown tool\"}";
        };
    }
}
