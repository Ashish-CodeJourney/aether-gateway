package com.aether.gateway.testkit.internal;

import com.aether.gateway.core.domain.pii.PiiCategory;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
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
 *       this recording gave it and the message still says the same.</li>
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
     * @param visible what the application was given to see, each part under its name, such as "text"
     * @param texts   every text a value can be masked in
     */
    public record View<M>(Function<M, String> mark, Function<M, Map<String, Object>> visible, Function<M, Stream<String>> texts) {
    }

    /** An answer as it was given to the application and as it was said. */
    public record Exchange<M>(M given, M said) {
    }

    private static final Pattern NUMBER = Pattern.compile("(_\\d+)?]$");
    private static final String SECRET = "SECRET";
    private static final String LEFT_OUT = "REDACTED";
    private static final Set<String> PERSONAL = Stream.of(PiiCategory.values()).map(Enum::name).filter(name -> !SECRET.equals(name)).collect(Collectors.toSet());

    private final View<M> view;
    private final Function<String, List<String>> placeholdersIn;
    private final String howToKeepAnswers;
    private final List<Exchange<M>> handedOut = new CopyOnWriteArrayList<>();
    private final Map<String, Supplier<Stream<Exchange<M>>>> marked = new ConcurrentHashMap<>();

    /**
     * @param placeholdersIn   the placeholders in a text that this recording can have masked a value with
     * @param howToKeepAnswers told when a message is not known: how an application sends an answer back so that it is
     */
    public EarlierAnswers(View<M> view, Function<String, List<String>> placeholdersIn, String howToKeepAnswers) {
        this.view = Objects.requireNonNull(view, "view");
        this.placeholdersIn = Objects.requireNonNull(placeholdersIn, "placeholdersIn");
        this.howToKeepAnswers = Objects.requireNonNull(howToKeepAnswers, "howToKeepAnswers");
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
     * holds nothing of the message but its placeholders, when a
     * placeholder would be sent.
     */
    public Optional<Exchange<M>> of(M message) {
        Optional<Exchange<M>> known = handedOut.stream().filter(exchange -> exchange.given() == message).findFirst().or(() -> markedAndUnchanged(message));
        if (known.isPresent()) {
            return known;
        }
        List<String> placeholders = view.texts().apply(message).flatMap(text -> placeholdersIn.apply(text).stream()).distinct().toList();
        if (!placeholders.isEmpty()) {
            throw new AssertionError("This request cannot be recorded: it holds " + String.join(", ", placeholders) + " in an earlier answer "
                    + whyItIsNotKnown(message) + whatElseHelps(placeholders));
        }
        return Optional.empty();
    }

    private Optional<Exchange<M>> markedAndUnchanged(M message) {
        Map<String, Object> visible = view.visible().apply(message);
        return asFarAsGivenUnderTheMarkOf(message).filter(exchange -> view.visible().apply(exchange.given()).equals(visible)).findFirst();
    }

    private Stream<Exchange<M>> asFarAsGivenUnderTheMarkOf(M message) {
        return Optional.ofNullable(view.mark().apply(message)).map(marked::get).map(Supplier::get).orElseGet(Stream::empty);
    }

    private String whyItIsNotKnown(M message) {
        if (view.mark().apply(message) == null) {
            return "that is not the message object the test was given, so it cannot be known whose value that was. " + howToKeepAnswers;
        }
        return asFarAsGivenUnderTheMarkOf(message).findFirst()
                .map(exchange -> "whose " + changed(exchange.given(), message) + " not what the test was given: it was altered, or joined with another answer, as "
                        + "Spring AI joins what a model streams before and after a tool call in a chat memory. Send the message object back unaltered.")
                .orElse("that this recording did not give, such as one from another test, so its real value is not known here. "
                        + "Keep message objects to their test and do not let a chat memory outlive a test: clear it before each one.");
    }

    private String changed(M given, M message) {
        Map<String, Object> before = view.visible().apply(given);
        List<String> parts = view.visible().apply(message).entrySet().stream()
                .filter(part -> !part.getValue().equals(before.get(part.getKey()))).map(Map.Entry::getKey).sorted().toList();
        return String.join(" and ", parts) + (parts.equals(List.of("text")) ? " is" : " are");
    }

    private static String whatElseHelps(List<String> placeholders) {
        return placeholders.stream().map(placeholder -> NUMBER.matcher(placeholder.substring(1)).replaceFirst(""))
                .map(label -> switch (label) {
                    case SECRET -> " A secret stays masked, and maskPersonalData = false does not change that; if the value is no secret, "
                            + "name its setting in notSecret on @AetherCassette, or do not give it to Redaction.secrets(...).";
                    case LEFT_OUT -> " The [REDACTED] is a field that was left out; take it out of excludeFields.";
                    case String personal when PERSONAL.contains(personal) -> " Or record this test with data that belongs to nobody. Turn the masking of "
                            + "personal data off for it: maskPersonalData = false on @AetherCassette, or Redaction.withoutPii().";
                    default -> " Or use data that the pattern given to Redaction.pattern(\"" + label + "\", ...) does not match.";
                }).distinct().collect(Collectors.joining());
    }
}
