package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.internal.EarlierAnswers;
import com.aether.gateway.testkit.internal.EarlierAnswers.Exchange;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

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

    /** Travels with an answer: in the message itself, in a copy with its metadata, and in one put together from the pieces of a stream. */
    private static final String MARK = "aether-testkit.answer";
    private static final String HOW_TO_KEEP_ANSWERS = "Send back that message object, or a copy with its metadata; a chat memory that stores only text loses it.";

    private final EarlierAnswers<AssistantMessage> answers;

    /** {@code placeholdersIn} gives the placeholders in a text that a value of this recording can have been masked with. */
    LiveMessages(Function<String, List<String>> placeholdersIn) {
        this.answers = new EarlierAnswers<>(new EarlierAnswers.View<>(LiveMessages::markOf, LiveMessages::visible, LiveMessages::texts), placeholdersIn, HOW_TO_KEEP_ANSWERS);
    }

    private static Map<String, Object> visible(AssistantMessage message) {
        return Map.of("text", textOrEmpty(message.getText()), "tool calls", message.getToolCalls().stream().map(Call::of).toList());
    }

    /** A mark for one answer of this recording. */
    static String newMark() {
        return UUID.randomUUID().toString();
    }

    static ChatResponse marked(String mark, ChatResponse given) {
        List<Generation> results = given.getResults();
        return new ChatResponse(IntStream.range(0, results.size()).mapToObj(index -> {
            AssistantMessage message = results.get(index).getOutput();
            Map<String, Object> metadata = new HashMap<>(message.getMetadata());
            metadata.put(MARK, mark + "#" + index);
            return new Generation(AssistantMessage.builder().content(message.getText()).toolCalls(message.getToolCalls()).media(message.getMedia())
                    .properties(metadata).build(), results.get(index).getMetadata());
        }).toList(), given.getMetadata());
    }

    void remember(ChatResponse live, ChatResponse given) {
        IntStream.range(0, Math.min(live.getResults().size(), given.getResults().size())).forEach(index ->
                answers.remember(given.getResults().get(index).getOutput(), live.getResults().get(index).getOutput()));
    }

    /** Each piece given is the recording of the live one at the same place. */
    void rememberPieces(List<ChatResponse> live, List<ChatResponse> given) {
        given.stream().flatMap(piece -> piece.getResults().stream()).map(result -> markOf(result.getOutput())).distinct().forEach(mark ->
                answers.rememberPieces(mark, () -> IntStream.iterate(given.size(), count -> count > 0, count -> count - 1)
                        .mapToObj(count -> new Exchange<>(joined(given.subList(0, count)), joined(live.subList(0, Math.min(count, live.size())))))));
    }

    Prompt restoredIn(Prompt prompt) {
        List<Message> messages = prompt.getInstructions();
        List<Optional<Exchange<AssistantMessage>>> earlier = messages.stream()
                .map(message -> message instanceof AssistantMessage answer ? answers.of(answer) : Optional.<Exchange<AssistantMessage>>empty()).toList();
        return prompt.mutate().messages(IntStream.range(0, messages.size()).<Message>mapToObj(index -> messages.get(index) instanceof ToolResponseMessage results
                ? restored(index, results, messages, earlier)
                : earlier.get(index).<Message>map(Exchange::said).orElse(messages.get(index))).toList()).build();
    }

    private static String markOf(AssistantMessage message) {
        return (String) message.getMetadata().get(MARK);
    }

    private static Stream<String> texts(AssistantMessage message) {
        return Stream.of(Stream.of(textOrEmpty(message.getText())),
                        message.getToolCalls().stream().map(Call::of).flatMap(call -> Stream.of(call.id(), call.name(), call.arguments())),
                        message.getMetadata().values().stream().filter(String.class::isInstance).map(String.class::cast))
                .flatMap(texts -> texts);
    }

    /** With the ids the provider gave its calls: the nth result with an id is for the nth call with it. */
    private static ToolResponseMessage restored(int index, ToolResponseMessage results, List<Message> messages,
                                                List<Optional<Exchange<AssistantMessage>>> earlier) {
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

    /** As an application puts a streamed answer together. */
    private static AssistantMessage joined(List<ChatResponse> pieces) {
        AtomicReference<ChatResponse> whole = new AtomicReference<>(new ChatResponse(List.of()));
        new MessageAggregator().aggregate(Flux.fromIterable(pieces), whole::set).blockLast();
        return whole.get().getResult().getOutput();
    }

    private static String textOrEmpty(String text) {
        return text == null ? "" : text;
    }
}
