package com.aether.gateway.testkit.internal;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * What a provider really said while a cassette is recorded, and what the
 * application was given for it. An application sends an earlier answer
 * back with its next request, and the provider must then get its own
 * words, not the placeholders they were masked with.
 *
 * <p>Different answers can look the same once they are masked, and a
 * wrong guess would send what one customer said into the conversation of
 * another. So nothing is ever put back because of how it looks:
 * <ol>
 *   <li>The very message this recording handed out is that answer.</li>
 *   <li>A message with a mark is the answer the mark was given to, if
 *       this recording gave it and the message still says the same.
 *       Otherwise the request is refused.</li>
 *   <li>Any other message is sent as the application built it, and
 *       refused if it holds a placeholder.</li>
 * </ol>
 *
 * <p>Shared by the TestKit's modules; not an API.
 */
public final class EarlierAnswers<M> {

    /**
     * What is looked at in a message.
     *
     * @param mark    what was attached to the answer to know it by, or null
     * @param visible what the application was given to see, compared with {@code equals}
     * @param texts   every text a value can be masked in
     */
    public record View<M>(Function<M, String> mark, Function<M, Object> visible, Function<M, Stream<String>> texts) {
    }

    /** An answer as it was given to the application and as it was said. */
    public record Exchange<M>(M given, M said) {
    }

    private static final String REFUSED = "This request cannot be recorded: ";
    private static final String WITHOUT_MASKING = "record this test with the masking of personal data off, using data that belongs to nobody "
            + "(maskPersonalData = false on @AetherCassette, or Redaction.withoutPii()).";
    private static final String FROM_ANOTHER_RECORDING = REFUSED + "it holds an earlier answer that this recording did not give, such as one from another test. "
            + "Its real values are not known here. Keep each test's message objects to itself and do not let a chat memory outlive a test: "
            + "clear it before each test. Or " + WITHOUT_MASKING;
    private static final String ALTERED = REFUSED + "it holds an earlier answer whose text or tool calls were altered after it was given, so what the provider "
            + "said cannot be put back. Send the message object back as it was given, also from a chat memory, or " + WITHOUT_MASKING;
    private static final String WITHOUT_ITS_IDENTITY = REFUSED + "it holds an earlier answer with masked values that is not the message object the test was given, "
            + "so it cannot be known whose values they were. Send back that message object, or in a Spring AI application a copy with its metadata: "
            + "a chat memory that stores only text loses it, and one shared by several tests mixes them up. Or " + WITHOUT_MASKING;

    private final View<M> view;
    private final Predicate<String> holdsAPlaceholder;
    private final List<Exchange<M>> handedOut = new CopyOnWriteArrayList<>();
    private final Map<String, Supplier<Stream<Exchange<M>>>> marked = new ConcurrentHashMap<>();

    /** {@code holdsAPlaceholder} tells whether a value of this recording can have been masked in a text. */
    public EarlierAnswers(View<M> view, Predicate<String> holdsAPlaceholder) {
        this.view = Objects.requireNonNull(view, "view");
        this.holdsAPlaceholder = Objects.requireNonNull(holdsAPlaceholder, "holdsAPlaceholder");
    }

    /** Keeps an answer, before the application is given it. */
    public void remember(M given, M said) {
        Exchange<M> exchange = new Exchange<>(given, said);
        handedOut.add(exchange);
        Optional.ofNullable(view.mark().apply(given)).ifPresent(mark -> marked.put(mark, () -> Stream.of(exchange)));
    }

    /**
     * Keeps an answer that is given in pieces, before the first of them.
     * The application puts them together itself, and can stop at any of
     * them: {@code asFarAsGiven} is the answer for each place, the whole
     * of it first.
     */
    public void rememberPieces(String mark, Supplier<Stream<Exchange<M>>> asFarAsGiven) {
        marked.put(mark, asFarAsGiven);
    }

    /**
     * What was said for this message of the application; empty when it is
     * to be sent as it is. Fails with an {@link AssertionError}, which
     * holds nothing of the message, when that cannot be known.
     */
    public Optional<Exchange<M>> of(M message) {
        Optional<Exchange<M>> itself = handedOut.stream().filter(exchange -> exchange.given() == message).findFirst();
        if (itself.isPresent()) {
            return itself;
        }
        String mark = view.mark().apply(message);
        if (mark != null) {
            return Optional.of(markedWith(mark, message));
        }
        if (view.texts().apply(message).anyMatch(holdsAPlaceholder)) {
            throw new AssertionError(WITHOUT_ITS_IDENTITY);
        }
        return Optional.empty();
    }

    private Exchange<M> markedWith(String mark, M message) {
        Supplier<Stream<Exchange<M>>> answer = marked.get(mark);
        if (answer == null) {
            throw new AssertionError(FROM_ANOTHER_RECORDING);
        }
        Object visible = view.visible().apply(message);
        return answer.get().filter(exchange -> view.visible().apply(exchange.given()).equals(visible)).findFirst()
                .orElseThrow(() -> new AssertionError(ALTERED));
    }
}
