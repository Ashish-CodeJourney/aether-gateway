package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.testkit.internal.EarlierAnswers;
import com.aether.gateway.testkit.internal.EarlierAnswers.Exchange;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Puts the live provider's own answers back into a request the application built from masked ones. */
final class LiveReplies {

    /** All that the application was given. What it adds to an answer itself, such as a mark for the provider's cache, is not part of it. */
    private record Whole(String content, List<ToolCall> toolCalls, List<ThinkingBlock> thinking) {
        static Whole of(ChatMessage message) {
            return new Whole(message.content(), message.toolCalls(), message.thinkingBlocks());
        }
    }

    private final EarlierAnswers<ChatMessage> answers = new EarlierAnswers<>(new EarlierAnswers.View<>(message -> null, Whole::of, LiveReplies::texts));

    void remember(ProviderResponse live, ProviderResponse masked) {
        if (live instanceof ProviderResponse.Completion said && masked instanceof ProviderResponse.Completion given) {
            IntStream.range(0, Math.min(said.response().choices().size(), given.response().choices().size())).forEach(index ->
                    remember(given.response().choices().get(index).message(), said.response().choices().get(index).message()));
        }
    }

    void remember(List<StreamChunk> live, List<StreamChunk> masked) {
        remember(joined(masked), joined(live));
    }

    private void remember(ChatMessage given, ChatMessage said) {
        answers.remember(given, said, Whole.of(said));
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

    private static List<String> texts(ChatMessage message) {
        return Stream.of(Stream.of(message.content()), message.toolCalls().stream().map(ToolCall::argumentsJson),
                        message.thinkingBlocks().stream().flatMap(block -> Stream.of(block.thinking(), block.signature(), block.data())))
                .flatMap(texts -> texts).map(text -> Objects.requireNonNullElse(text, "")).toList();
    }

    /** All of it together: the thinking with the signature that is its own. */
    private static ChatMessage restored(ChatMessage sent, ChatMessage said) {
        return new ChatMessage(sent.role(), said.content(), said.toolCalls(), sent.toolCallId(), sent.cacheControl(), said.thinkingBlocks(), sent.attachments());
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

    private static ChatMessage joined(List<StreamChunk> chunks) {
        Map<Integer, List<ToolCallDelta>> calls = chunks.stream().flatMap(chunk -> chunk.toolCallDeltas().stream())
                .collect(Collectors.groupingBy(ToolCallDelta::index, TreeMap::new, Collectors.toList()));
        return new ChatMessage("assistant",
                chunks.stream().map(StreamChunk::deltaContent).filter(Objects::nonNull).collect(Collectors.joining()),
                calls.values().stream().filter(LiveReplies::isNamed).map(LiveReplies::joinedCall).toList(), null, null,
                joinedThinking(chunks.stream().map(StreamChunk::thinkingDelta).filter(Objects::nonNull).toList()));
    }

    private static boolean isNamed(List<ToolCallDelta> deltas) {
        return deltas.get(0).functionName() != null && !deltas.get(0).functionName().isBlank();
    }

    private static ToolCall joinedCall(List<ToolCallDelta> deltas) {
        return new ToolCall(deltas.get(0).id(), null, deltas.get(0).functionName(),
                deltas.stream().map(ToolCallDelta::argumentsFragment).filter(Objects::nonNull).collect(Collectors.joining()));
    }

    /** A block of thinking comes in pieces and ends with its signature. */
    private static List<ThinkingBlock> joinedThinking(List<ThinkingBlock> deltas) {
        List<ThinkingBlock> blocks = new ArrayList<>();
        StringBuilder thought = new StringBuilder();
        for (ThinkingBlock delta : deltas) {
            if (delta.isRedacted()) {
                blocks.add(delta);
                continue;
            }
            thought.append(Objects.requireNonNullElse(delta.thinking(), ""));
            if (delta.signature() != null) {
                blocks.add(ThinkingBlock.thinking(thought.toString(), delta.signature()));
                thought.setLength(0);
            }
        }
        if (!thought.isEmpty()) {
            blocks.add(ThinkingBlock.thinking(thought.toString(), null));
        }
        return List.copyOf(blocks);
    }
}
