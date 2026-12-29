package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.testkit.internal.EarlierAnswers;
import com.aether.gateway.testkit.internal.EarlierAnswers.Exchange;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Puts the live provider's own answers back into a request the
 * application built from masked ones. A gateway message has no place for
 * a mark that would not be sent, so only the very message that was given
 * is known; what an application put together from a stream is not.
 */
final class LiveReplies {

    private static final String HOW_TO_KEEP_ANSWERS = "Send back the message object you were given. A copy is not known, nor what a chat memory wrote down and read back, "
            + "nor an answer put together from a stream.";

    private final EarlierAnswers<ChatMessage> answers;

    LiveReplies(Redaction redaction) {
        this.answers = new EarlierAnswers<>(new EarlierAnswers.View<>(message -> null, message -> Map.of("message", message), LiveReplies::texts),
                redaction::placeholdersIn, HOW_TO_KEEP_ANSWERS);
    }

    void remember(ProviderResponse live, ProviderResponse masked) {
        if (live instanceof ProviderResponse.Completion said && masked instanceof ProviderResponse.Completion given) {
            IntStream.range(0, Math.min(said.response().choices().size(), given.response().choices().size())).forEach(index ->
                    answers.remember(given.response().choices().get(index).message(), said.response().choices().get(index).message()));
        }
    }

    ChatCompletionRequest restoredIn(ChatCompletionRequest request) {
        List<ChatMessage> messages = request.messages();
        List<Optional<Exchange<ChatMessage>>> earlier = messages.stream()
                .map(message -> "assistant".equals(message.role()) ? answers.of(message) : Optional.<Exchange<ChatMessage>>empty()).toList();
        List<ChatMessage> restored = IntStream.range(0, messages.size()).mapToObj(index -> messages.get(index).toolCallId() == null
                ? earlier.get(index).map(exchange -> restored(messages.get(index), exchange.said())).orElse(messages.get(index))
                : answering(callAnsweredAt(index, messages, earlier), messages.get(index))).toList();
        return restored.equals(messages) ? request : request.withMessages(restored);
    }

    private static Stream<String> texts(ChatMessage message) {
        return Stream.of(Stream.of(message.content()),
                        message.toolCalls().stream().flatMap(call -> Stream.of(call.id(), call.functionName(), call.argumentsJson())),
                        message.thinkingBlocks().stream().flatMap(block -> Stream.of(block.thinking(), block.signature(), block.data())))
                .flatMap(texts -> texts).filter(Objects::nonNull);
    }

    /**
     * All of it together: the thinking with the signature that is its own.
     * An application that was given none, because the recording leaves it
     * out, does not send any, so none is added.
     */
    private static ChatMessage restored(ChatMessage sent, ChatMessage said) {
        return new ChatMessage(sent.role(), said.content(), said.toolCalls(), sent.toolCallId(), sent.cacheControl(),
                sent.thinkingBlocks().isEmpty() ? List.of() : said.thinkingBlocks(), sent.attachments());
    }

    /** The id the provider gave the call this result is for: the nth result with an id is for the nth call with it. */
    private static String callAnsweredAt(int index, List<ChatMessage> messages, List<Optional<Exchange<ChatMessage>>> earlier) {
        String id = messages.get(index).toolCallId();
        int calling = IntStream.iterate(index - 1, at -> at >= 0, at -> at - 1)
                .filter(at -> messages.get(at).toolCalls().stream().anyMatch(call -> id.equals(call.id()))).findFirst().orElse(-1);
        if (calling < 0 || earlier.get(calling).isEmpty()) {
            return id;
        }
        long resultsBefore = messages.subList(calling + 1, index).stream().filter(message -> id.equals(message.toolCallId())).count();
        List<ToolCall> given = messages.get(calling).toolCalls();
        List<ToolCall> said = earlier.get(calling).get().said().toolCalls();
        return IntStream.range(0, Math.min(given.size(), said.size())).filter(at -> id.equals(given.get(at).id()))
                .skip(resultsBefore).mapToObj(at -> said.get(at).id()).filter(Objects::nonNull).findFirst().orElse(id);
    }

    private static ChatMessage answering(String callId, ChatMessage result) {
        return new ChatMessage(result.role(), result.content(), result.toolCalls(), callId, result.cacheControl(), result.thinkingBlocks(), result.attachments());
    }
}
