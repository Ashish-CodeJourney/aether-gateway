package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.cassette.EarlierAnswers;
import com.aether.gateway.testkit.cassette.EarlierAnswers.Exchange;
import com.aether.gateway.testkit.cassette.EarlierAnswers.Kind;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

/**
 * Puts a model's own earlier messages back into a prompt while recording:
 * with the values the recording masks, and with what only this provider's
 * message has, such as its reasoning.
 */
final class LiveMessages {

    /** Without the type of a tool call, which one provider leaves out and another does not. */
    private record Call(String id, String name, String arguments) {
        static Call of(AssistantMessage.ToolCall call) {
            return new Call(textOrEmpty(call.id()), textOrEmpty(call.name()), textOrEmpty(call.arguments()));
        }
    }

    private record Content(MessageType type, String text, List<Call> calls, List<ToolResponse> results, List<Object> media) {
        static Content of(Message message) {
            return new Content(message.getMessageType(), textOrEmpty(message.getText()),
                    message instanceof AssistantMessage answer ? answer.getToolCalls().stream().map(Call::of).toList() : List.of(),
                    message instanceof ToolResponseMessage results ? results.getResponses() : List.of(),
                    message instanceof UserMessage question ? question.getMedia().stream().map(Media::getData).toList() : List.of());
        }
    }

    private final EarlierAnswers<Message> answers = new EarlierAnswers<>(LiveMessages::kindOf, Content::of);

    void remember(Prompt asked, ChatResponse live, ChatResponse given) {
        IntStream.range(0, Math.min(live.getResults().size(), given.getResults().size())).forEach(index -> answers.remember(
                asked.getInstructions(), given.getResults().get(index).getOutput(), live.getResults().get(index).getOutput()));
    }

    /** As an application puts a streamed answer together. */
    void remember(Prompt asked, List<ChatResponse> live, List<ChatResponse> given) {
        remember(asked, joined(live), joined(given));
    }

    Prompt restoredIn(Prompt prompt) {
        List<Message> messages = prompt.getInstructions();
        List<Optional<Exchange<Message>>> earlier = IntStream.range(0, messages.size())
                .mapToObj(index -> messages.get(index) instanceof AssistantMessage ? answers.at(index, messages) : Optional.<Exchange<Message>>empty())
                .toList();
        return prompt.mutate().messages(IntStream.range(0, messages.size()).mapToObj(index -> messages.get(index) instanceof ToolResponseMessage results
                ? restored(index, results, messages, earlier)
                : earlier.get(index).map(Exchange::said).orElse(messages.get(index))).toList()).build();
    }

    private static Kind kindOf(Message message) {
        return switch (message.getMessageType()) {
            case SYSTEM -> Kind.SYSTEM;
            case ASSISTANT -> message instanceof AssistantMessage answer && answer.hasToolCalls() ? Kind.TOOL_CALLS : Kind.ANSWER;
            case TOOL -> Kind.TOOL_RESULTS;
            default -> Kind.USER;
        };
    }

    /** With the ids the provider gave its calls: the nth result with an id is for the nth call with it. */
    private static ToolResponseMessage restored(int index, ToolResponseMessage results, List<Message> messages, List<Optional<Exchange<Message>>> earlier) {
        int calling = IntStream.iterate(index - 1, at -> at >= 0, at -> at - 1)
                .filter(at -> messages.get(at) instanceof AssistantMessage answer && answer.hasToolCalls()).findFirst().orElse(-1);
        if (calling < 0 || earlier.get(calling).isEmpty()) {
            return results;
        }
        List<String> given = idsOf(messages.get(calling));
        List<String> said = idsOf(earlier.get(calling).get().said());
        List<ToolResponse> responses = results.getResponses();
        List<ToolResponse> restored = IntStream.range(0, responses.size()).mapToObj(at -> {
            ToolResponse response = responses.get(at);
            long before = responses.subList(0, at).stream().filter(other -> textOrEmpty(other.id()).equals(textOrEmpty(response.id()))).count();
            return IntStream.range(0, Math.min(given.size(), said.size())).filter(call -> given.get(call).equals(textOrEmpty(response.id()))).skip(before)
                    .mapToObj(said::get).filter(id -> !id.equals(textOrEmpty(response.id()))).findFirst()
                    .map(id -> new ToolResponse(id, response.name(), response.responseData())).orElse(response);
        }).toList();
        return restored.equals(responses) ? results : ToolResponseMessage.builder().responses(restored).metadata(results.getMetadata()).build();
    }

    private static List<String> idsOf(Message answer) {
        return ((AssistantMessage) answer).getToolCalls().stream().map(call -> textOrEmpty(call.id())).toList();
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
