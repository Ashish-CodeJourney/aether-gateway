package com.aether.gateway.testkit.cassette;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * What a provider really said while a cassette is recorded, and what the
 * application was given for it, for code that records messages of type
 * {@code M}. An application sends an earlier answer back with its next
 * request, and the provider must then get its own words, not the
 * placeholders they were masked with.
 *
 * <p>Different answers can look the same once they are masked. An answer
 * is therefore known by the conversation it was given in, never by its
 * text alone: it is the very object that was given, or the messages
 * before it are those the provider was asked with, or the end of them
 * when the application shortens its history. System messages may differ,
 * and calls of tools may be left out. If that leaves more than one answer
 * or none, the request is refused, because a guess could send what one
 * customer said into the conversation of another. An answer in which
 * nothing was masked is sent as the application sends it.
 */
public final class EarlierAnswers<M> {

    /** What a message is to a conversation. {@code USER} stands for every message the application wrote. */
    public enum Kind { SYSTEM, USER, ANSWER, TOOL_CALLS, TOOL_RESULTS }

    /** An answer of the provider, as it was given to the application and as it was said. */
    public record Exchange<M>(M given, M said) {
    }

    private record Remembered<M>(List<Turn> conversation, Object looks, Exchange<M> exchange) {
    }

    private record Turn(Kind kind, Object content) {
    }

    private final Function<M, Kind> kind;
    private final Function<M, Object> content;
    private final List<Remembered<M>> answers = new CopyOnWriteArrayList<>();

    /**
     * @param kind    what each message is
     * @param content what makes two messages the same to a reader, compared with {@code equals}
     */
    public EarlierAnswers(Function<M, Kind> kind, Function<M, Object> content) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.content = Objects.requireNonNull(content, "content");
    }

    /** Keeps an answer to this conversation, whose messages are those the application sent. */
    public void remember(List<M> conversation, M given, M said) {
        answers.add(new Remembered<>(turns(conversation), content.apply(given), new Exchange<>(given, said)));
    }

    /**
     * What was said for the message at this place of a conversation; empty
     * for one that is no masked answer of the provider. Fails with an
     * {@link AssertionError} when it could be more than one.
     */
    public Optional<Exchange<M>> at(int index, List<M> conversation) {
        M message = conversation.get(index);
        Object looks = content.apply(message);
        List<Remembered<M>> alike = answers.stream().filter(answer -> answer.looks().equals(looks)).toList();
        Optional<Exchange<M>> itself = alike.stream().map(Remembered::exchange).filter(exchange -> exchange.given() == message).findFirst();
        if (itself.isPresent() || alike.isEmpty()) {
            return itself;
        }
        List<Remembered<M>> ofThisConversation = inTheConversation(turns(conversation.subList(0, index)), alike);
        if (ofThisConversation.isEmpty() && alike.stream().allMatch(answer -> content.apply(answer.exchange().said()).equals(looks))) {
            return Optional.empty();
        }
        if (ofThisConversation.isEmpty() || !interchangeable(ofThisConversation)) {
            throw new AssertionError(unknown(index + 1, ofThisConversation.isEmpty()));
        }
        return Optional.of(ofThisConversation.getLast().exchange());
    }

    /** From the strictest comparison to the most lenient, the first that any answer passes. */
    private List<Remembered<M>> inTheConversation(List<Turn> before, List<Remembered<M>> alike) {
        Predicate<Turn> notSystem = turn -> turn.kind() != Kind.SYSTEM;
        Predicate<Turn> notOfTools = turn -> turn.kind() != Kind.TOOL_CALLS && turn.kind() != Kind.TOOL_RESULTS;
        return Stream.<Predicate<Remembered<M>>>of(
                        answer -> answer.conversation().equals(before),
                        answer -> endsWith(only(notSystem, answer.conversation()), only(notSystem, before)),
                        answer -> endsWith(only(notSystem.and(notOfTools), answer.conversation()), only(notSystem.and(notOfTools), before)))
                .map(sameConversation -> alike.stream().filter(sameConversation).toList())
                .filter(found -> !found.isEmpty())
                .findFirst().orElse(List.of());
    }

    /** The same answer, or answers to the same messages that say the same and differ only in what a reader does not see. */
    private boolean interchangeable(List<Remembered<M>> found) {
        return found.stream().map(answer -> answer.exchange().said()).distinct().count() == 1
                || found.stream().map(Remembered::conversation).distinct().count() == 1
                        && found.stream().map(answer -> content.apply(answer.exchange().said())).distinct().count() == 1;
    }

    private List<Turn> turns(List<M> messages) {
        return messages.stream().map(message -> new Turn(kind.apply(message), content.apply(message))).toList();
    }

    private static List<Turn> only(Predicate<Turn> kept, List<Turn> turns) {
        return turns.stream().filter(kept).toList();
    }

    private static boolean endsWith(List<Turn> whole, List<Turn> end) {
        return whole.size() >= end.size() && IntStream.range(0, end.size()).allMatch(index -> whole.get(whole.size() - end.size() + index).equals(end.get(index)));
    }

    private static String unknown(int number, boolean noConversation) {
        return "This request cannot be recorded: message " + number + " is an earlier answer in which values were masked, and "
                + (noConversation
                        ? "the messages before it are not those it was given for"
                        : "more than one answer looks like it")
                + ". The provider must get its own words back, and a guess could send it those of another conversation. Send the messages before an answer as they were "
                + "when it was given, let the tests ask different questions, or, if only personal data is masked, turn that masking off for this test.";
    }
}
