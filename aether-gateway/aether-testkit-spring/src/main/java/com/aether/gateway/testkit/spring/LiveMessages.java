package com.aether.gateway.testkit.spring;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

/**
 * What a model really said during a recording, by what the application was
 * given for it. When the application sends an earlier answer back, the
 * model must get its own message: with the values the recording masks, and
 * with what only this provider's message has, such as its reasoning.
 */
final class LiveMessages {

    private record Given(String text, List<AssistantMessage.ToolCall> toolCalls) {
        static Given of(AssistantMessage message) {
            return new Given(message.getText() == null ? "" : message.getText(), message.getToolCalls());
        }
    }

    private final Map<Given, AssistantMessage> said = new ConcurrentHashMap<>();
    private final Map<String, String> callIds = new ConcurrentHashMap<>();

    void remember(ChatResponse live, ChatResponse given) {
        IntStream.range(0, Math.min(live.getResults().size(), given.getResults().size())).forEach(index ->
                remember(live.getResults().get(index).getOutput(), given.getResults().get(index).getOutput()));
    }

    /** As an application puts a streamed answer together. */
    void remember(List<ChatResponse> live, List<ChatResponse> given) {
        remember(joined(live), joined(given));
    }

    Prompt restoredIn(Prompt prompt) {
        return prompt.mutate().messages(prompt.getInstructions().stream().map(this::restored).toList()).build();
    }

    private void remember(AssistantMessage live, AssistantMessage given) {
        said.put(Given.of(given), live);
        IntStream.range(0, Math.min(live.getToolCalls().size(), given.getToolCalls().size()))
                .forEach(index -> callIds.put(textOrEmpty(given.getToolCalls().get(index).id()), textOrEmpty(live.getToolCalls().get(index).id())));
    }

    private Message restored(Message message) {
        return switch (message) {
            case AssistantMessage answer -> said.getOrDefault(Given.of(answer), answer);
            case ToolResponseMessage results -> restored(results);
            default -> message;
        };
    }

    private ToolResponseMessage restored(ToolResponseMessage results) {
        List<ToolResponseMessage.ToolResponse> restored = results.getResponses().stream()
                .map(result -> callIds.getOrDefault(textOrEmpty(result.id()), textOrEmpty(result.id())).equals(textOrEmpty(result.id())) ? result
                        : new ToolResponseMessage.ToolResponse(callIds.get(result.id()), result.name(), result.responseData()))
                .toList();
        return restored.equals(results.getResponses()) ? results
                : ToolResponseMessage.builder().responses(restored).metadata(results.getMetadata()).build();
    }

    private static ChatResponse joined(List<ChatResponse> pieces) {
        AtomicReference<ChatResponse> whole = new AtomicReference<>(new ChatResponse(List.of()));
        new MessageAggregator().aggregate(Flux.fromIterable(pieces), whole::set).blockLast();
        return whole.get();
    }

    private static String textOrEmpty(String text) {
        return text == null ? "" : text;
    }
}
