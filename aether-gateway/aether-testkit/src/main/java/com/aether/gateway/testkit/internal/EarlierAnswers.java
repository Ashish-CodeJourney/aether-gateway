package com.aether.gateway.testkit.internal;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * What a provider really said while a cassette is recorded, and what the
 * application was given for it. An application sends an earlier answer
 * back with its next request, and the provider must then get its own
 * words, not the placeholders they were masked with.
 *
 * <p>Different answers can look the same once they are masked, and a
 * wrong guess would send what one customer said into the conversation of
 * another. So an answer is put back when it is known to be that one, or
 * when every answer it could be is the same. Otherwise the request is
 * refused. The conversation around it is not looked at, because
 * applications shorten and rewrite it.
 *
 * <p>Shared by the TestKit's modules; not an API.
 */
public final class EarlierAnswers<M> {

    /**
     * How messages are compared.
     *
     * @param mark  what was attached to the answer to know it by, or null
     * @param whole everything the application was given, compared with {@code equals}
     * @param texts the texts in it a value can be masked in, always in the same order
     */
    public record View<M>(Function<M, String> mark, Function<M, Object> whole, Function<M, List<String>> texts) {
    }

    /** An answer as it was given to the application and as it was said. */
    public record Exchange<M>(M given, M said) {
    }

    private record Remembered<M>(Exchange<M> exchange, Object whole, Object original, List<String> given, List<String> said) {
    }

    private static final Pattern PLACEHOLDER = Pattern.compile("\\[(?:[A-Z][A-Z0-9_]*_\\d{1,8}|REDACTED)]");
    private static final Pattern DECORATION = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final String WAYS_OUT = " Guessing could send one customer's data into the conversation of another. Turn the masking of personal data off "
            + "for this test, with test data that belongs to nobody (maskPersonalData = false on @AetherCassette, or Redaction.withoutPii()), "
            + "or have one conversation per test and send its answers back as they were given.";

    private final View<M> view;
    private final List<Remembered<M>> answers = new CopyOnWriteArrayList<>();

    public EarlierAnswers(View<M> view) {
        this.view = Objects.requireNonNull(view, "view");
    }

    /** Keeps an answer. {@code original} is all that was said, seen or not, in a form that {@code equals} compares. */
    public void remember(M given, M said, Object original) {
        answers.add(new Remembered<>(new Exchange<>(given, said), view.whole().apply(given), original, plain(given), plain(said)));
    }

    /**
     * What was said for this message of the application; empty when it is
     * to be sent as it is. Fails with an {@link AssertionError}, which
     * holds nothing of the message, when that cannot be known.
     */
    public Optional<Exchange<M>> of(M message) {
        Object whole = view.whole().apply(message);
        String mark = view.mark().apply(message);
        List<Remembered<M>> alike = answers.stream().filter(answer -> answer.whole().equals(whole)).toList();
        Optional<Exchange<M>> itself = answers.stream().map(Remembered::exchange).filter(exchange -> exchange.given() == message).findFirst()
                .or(() -> alike.stream().map(Remembered::exchange)
                        .filter(exchange -> mark != null && mark.equals(view.mark().apply(exchange.given()))).findFirst());
        if (itself.isPresent()) {
            return itself;
        }
        boolean masked = view.texts().apply(message).stream().anyMatch(EarlierAnswers::holdsAPlaceholder);
        if (alike.isEmpty()) {
            if (masked) {
                throw new AssertionError("This request cannot be recorded: it holds an earlier answer with masked values that the application has altered, "
                        + "so it cannot be known which answer it was." + WAYS_OUT);
            }
            return Optional.empty();
        }
        if (alike.stream().map(Remembered::original).distinct().count() > 1 || couldBeCutFromAnother(message, alike.getLast())) {
            throw new AssertionError("This request cannot be recorded: it holds an earlier answer that looks the same as another one that was different "
                    + "before its values were masked, so it cannot be known which of them it is." + WAYS_OUT);
        }
        return Optional.of(alike.getLast().exchange());
    }

    /**
     * Whether another answer has a masked text of the message in it that
     * stood for something else there. An application may have taken a
     * greeting, the end of a line or the markup away, and then it is
     * another answer that it equals, so only letters and digits count.
     */
    private boolean couldBeCutFromAnother(M message, Remembered<M> candidate) {
        List<String> texts = view.texts().apply(message);
        return IntStream.range(0, texts.size()).filter(index -> holdsAPlaceholder(texts.get(index))).anyMatch(index -> answers.stream()
                .anyMatch(answer -> IntStream.range(0, Math.min(answer.given().size(), answer.said().size()))
                        .anyMatch(at -> answer.given().get(at).contains(candidate.given().get(index)) && !answer.said().get(at).contains(candidate.said().get(index)))));
    }

    private List<String> plain(M message) {
        return view.texts().apply(message).stream().map(text -> DECORATION.matcher(text).replaceAll("").toLowerCase(Locale.ROOT)).toList();
    }

    private static boolean holdsAPlaceholder(String text) {
        return PLACEHOLDER.matcher(text).find();
    }
}
