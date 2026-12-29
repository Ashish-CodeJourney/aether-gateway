package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * What the live provider said during a recording, by the masked form the
 * application was given. An application sends an earlier answer back with
 * its next request; the provider must then get its own words, not
 * placeholders.
 */
final class LiveReplies {

    private record Turn(String content, List<ToolCall> toolCalls) {
        static Turn of(ChatMessage message) {
            return new Turn(message.content(), message.toolCalls());
        }
    }

    private final Map<Turn, Turn> turns = new ConcurrentHashMap<>();
    private final Map<String, String> callIds = new ConcurrentHashMap<>();
    private final Map<ThinkingBlock, ThinkingBlock> thinking = new ConcurrentHashMap<>();

    void remember(ProviderResponse live, ProviderResponse masked) {
        if (live instanceof ProviderResponse.Completion said && masked instanceof ProviderResponse.Completion given) {
            IntStream.range(0, Math.min(said.response().choices().size(), given.response().choices().size())).forEach(index ->
                    remember(said.response().choices().get(index).message(), given.response().choices().get(index).message()));
        }
    }

    void remember(List<StreamChunk> live, List<StreamChunk> masked) {
        remember(joined(live), joined(masked));
    }

    ChatCompletionRequest restoredIn(ChatCompletionRequest request) {
        List<ChatMessage> restored = request.messages().stream().map(this::restored).toList();
        return restored.equals(request.messages()) ? request : request.withMessages(restored);
    }

    private void remember(ChatMessage said, ChatMessage given) {
        remember(Turn.of(said), Turn.of(given));
        IntStream.range(0, Math.min(said.thinkingBlocks().size(), given.thinkingBlocks().size()))
                .forEach(index -> thinking.put(given.thinkingBlocks().get(index), said.thinkingBlocks().get(index)));
    }

    private void remember(Turn said, Turn given) {
        turns.put(given, said);
        IntStream.range(0, Math.min(said.toolCalls().size(), given.toolCalls().size()))
                .filter(index -> said.toolCalls().get(index).id() != null && given.toolCalls().get(index).id() != null)
                .forEach(index -> callIds.put(given.toolCalls().get(index).id(), said.toolCalls().get(index).id()));
    }

    private ChatMessage restored(ChatMessage message) {
        if (message.toolCallId() != null) {
            return new ChatMessage(message.role(), message.content(), message.toolCalls(), callIds.getOrDefault(message.toolCallId(), message.toolCallId()),
                    message.cacheControl(), message.thinkingBlocks(), message.attachments());
        }
        if (!"assistant".equals(message.role())) {
            return message;
        }
        Turn said = turns.getOrDefault(Turn.of(message), Turn.of(message));
        return new ChatMessage(message.role(), said.content(), said.toolCalls(), message.toolCallId(), message.cacheControl(),
                message.thinkingBlocks().stream().map(block -> thinking.getOrDefault(block, block)).toList(), message.attachments());
    }

    private static Turn joined(List<StreamChunk> chunks) {
        Map<Integer, List<ToolCallDelta>> calls = chunks.stream().flatMap(chunk -> chunk.toolCallDeltas().stream())
                .collect(Collectors.groupingBy(ToolCallDelta::index, TreeMap::new, Collectors.toList()));
        return new Turn(
                chunks.stream().map(StreamChunk::deltaContent).filter(Objects::nonNull).collect(Collectors.joining()),
                calls.values().stream().filter(LiveReplies::isNamed).map(LiveReplies::joinedCall).toList());
    }

    private static boolean isNamed(List<ToolCallDelta> deltas) {
        return deltas.get(0).functionName() != null && !deltas.get(0).functionName().isBlank();
    }

    private static ToolCall joinedCall(List<ToolCallDelta> deltas) {
        return new ToolCall(deltas.get(0).id(), null, deltas.get(0).functionName(),
                deltas.stream().map(ToolCallDelta::argumentsFragment).filter(Objects::nonNull).collect(Collectors.joining()));
    }
}
