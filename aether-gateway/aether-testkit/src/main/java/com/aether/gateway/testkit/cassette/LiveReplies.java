package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.testkit.cassette.EarlierAnswers.Exchange;
import com.aether.gateway.testkit.cassette.EarlierAnswers.Kind;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Puts the live provider's own answers back into a request the application built from masked ones. */
final class LiveReplies {

    private record Content(String role, String content, List<ToolCall> toolCalls, String toolCallId, List<Attachment> attachments) {
        static Content of(ChatMessage message) {
            return new Content(message.role(), message.content(), message.toolCalls(), message.toolCallId(), message.attachments());
        }
    }

    private final EarlierAnswers<ChatMessage> answers = new EarlierAnswers<>(LiveReplies::kindOf, Content::of);

    void remember(ChatCompletionRequest asked, ProviderResponse live, ProviderResponse masked) {
        if (live instanceof ProviderResponse.Completion said && masked instanceof ProviderResponse.Completion given) {
            IntStream.range(0, Math.min(said.response().choices().size(), given.response().choices().size())).forEach(index -> answers.remember(
                    asked.messages(), given.response().choices().get(index).message(), said.response().choices().get(index).message()));
        }
    }

    void remember(ChatCompletionRequest asked, List<StreamChunk> live, List<StreamChunk> masked) {
        answers.remember(asked.messages(), joined(masked), joined(live));
    }

    ChatCompletionRequest restoredIn(ChatCompletionRequest request) {
        List<ChatMessage> messages = request.messages();
        List<Optional<Exchange<ChatMessage>>> earlier = IntStream.range(0, messages.size())
                .mapToObj(index -> "assistant".equals(messages.get(index).role()) ? answers.at(index, messages) : Optional.<Exchange<ChatMessage>>empty())
                .toList();
        List<ChatMessage> restored = IntStream.range(0, messages.size()).mapToObj(index -> messages.get(index).toolCallId() == null
                ? earlier.get(index).map(exchange -> restored(messages.get(index), exchange)).orElse(messages.get(index))
                : answering(callAnsweredAt(index, messages, earlier), messages.get(index))).toList();
        return restored.equals(messages) ? request : request.withMessages(restored);
    }

    private static Kind kindOf(ChatMessage message) {
        return switch (message.role()) {
            case "system", "developer" -> Kind.SYSTEM;
            case "assistant" -> message.toolCalls().isEmpty() ? Kind.ANSWER : Kind.TOOL_CALLS;
            case "tool" -> Kind.TOOL_RESULTS;
            default -> Kind.USER;
        };
    }

    /** What the application left out of its answer, such as the thinking, stays out. */
    private static ChatMessage restored(ChatMessage sent, Exchange<ChatMessage> exchange) {
        ChatMessage said = exchange.said();
        return new ChatMessage(sent.role(), said.content(), said.toolCalls(), sent.toolCallId(), sent.cacheControl(),
                thinking(sent.thinkingBlocks(), exchange.given().thinkingBlocks(), said.thinkingBlocks()), sent.attachments());
    }

    private static List<ThinkingBlock> thinking(List<ThinkingBlock> sent, List<ThinkingBlock> given, List<ThinkingBlock> said) {
        return IntStream.range(0, sent.size()).mapToObj(index -> {
            ThinkingBlock block = sent.get(index);
            int place = index < given.size() && given.get(index).equals(block) ? index : given.indexOf(block);
            return place < 0 || place >= said.size() ? block : said.get(place);
        }).toList();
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
