package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiDetector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * What a recording masks before a cassette is written. A masked value is
 * replaced by a placeholder such as {@code [EMAIL_1]} or
 * {@code [SECRET_2]}; within one interaction the same value always gets
 * the same placeholder, and a placeholder already in a request keeps its
 * number to itself. Replay masks the request it receives the same
 * way before comparing, so a request still finds its recording, and
 * answers with the masked text.
 *
 * <p>{@link #defaults()} masks:
 * <ul>
 *   <li>API keys and tokens by shape: {@code sk-...}, {@code sk-ant-...}, AWS access key ids,
 *       GitHub tokens, JWTs, private key blocks, Google, Groq, xAI, Hugging Face and Slack keys,
 *       and anything after {@code Bearer};</li>
 *   <li>personal data, with the gateway's own PII detector: email addresses, phone numbers,
 *       card numbers, IBANs, US social security numbers and IP addresses.</li>
 * </ul>
 * Add the exact values of your own secrets with {@link #secrets}. Keys
 * and configured secrets are always masked; {@link #pii} and
 * {@link #withoutPii()} only choose the personal data.
 *
 * <p>Masking rewrites text values, including a value a provider streamed
 * in pieces. It cannot rewrite a field name or a number. When the
 * session closes, the finished cassette is searched once more for
 * configured secrets, long parts of them and key-shaped text, and if any
 * is left nothing is written ({@link CassetteSecretException}).
 *
 * <p>A configured secret is also found where it is written inside JSON.
 * In the text of a provider's error, any run of six or more characters
 * that begins or ends a configured secret is masked as well, because a
 * provider that refuses a key often repeats part of it.
 *
 * <p>HTTP headers are never part of a cassette: it holds the gateway's
 * request and response types, which have none.
 *
 * <p>Instances are immutable; every method returns a new one.
 */
public final class Redaction {

    /** A configured secret has at least this many characters; a shorter one would match ordinary text. */
    public static final int SHORTEST_SECRET = 6;

    private static final String EXCLUDED = "[REDACTED]";
    private static final String SECRET = "SECRET";
    private static final List<String> INTERACTION_PARTS = List.of("request", "response", "error", "chunks");
    private static final List<String> ANSWER_PARTS = List.of("response", "error", "chunks");
    private static final Pattern LABEL = Pattern.compile("[A-Z][A-Z0-9_]*");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\[([A-Z][A-Z0-9_]*)_(\\d{1,8})]");
    private static final Pattern ERROR_MESSAGE_LINE = Pattern.compile("\\s*\"message\": \".*");
    private static final String NOT_INSIDE_A_WORD = "(?<![A-Za-z0-9_-])";
    private static final List<Pattern> KEY_SHAPES = Stream.of(
                    "(?i)\\bBearer\\s+[A-Za-z0-9._~+/-]{16,}=*",
                    NOT_INSIDE_A_WORD + "AIza[0-9A-Za-z_-]{35}",
                    NOT_INSIDE_A_WORD + "gsk_[A-Za-z0-9]{20,}",
                    NOT_INSIDE_A_WORD + "xai-[A-Za-z0-9]{20,}",
                    NOT_INSIDE_A_WORD + "hf_[A-Za-z0-9]{20,}",
                    NOT_INSIDE_A_WORD + "xox[abprs]-[A-Za-z0-9-]{10,}")
            .map(Pattern::compile)
            .toList();

    private record Labelled(String label, Pattern pattern) {
    }

    /** {@code value} is what gets a placeholder: for a secret, the secret itself, however the text spells it. */
    private record Finding(int start, int end, String label, String value) {
    }

    /**
     * Hands out placeholders for one interaction: the same value gets the
     * same placeholder, numbered per label in order of appearance. A
     * placeholder that is already in the text stands for a value masked
     * earlier in the conversation, so its number is not given out again.
     */
    private static final class Placeholders {
        private final Map<String, String> byValue = new HashMap<>();
        private final Map<String, Integer> lastNumber = new HashMap<>();

        void keep(Object node) {
            if (node instanceof String text) {
                PLACEHOLDER.matcher(text).results().forEach(held -> lastNumber.merge(held.group(1), Integer.parseInt(held.group(2)), Math::max));
            } else if (node instanceof Map<?, ?> map) {
                map.values().forEach(this::keep);
            } else if (node instanceof List<?> list) {
                list.forEach(this::keep);
            }
        }

        String forValue(String label, String value) {
            return byValue.computeIfAbsent(value, unseen -> "[" + label + "_" + lastNumber.merge(label, 1, Integer::sum) + "]");
        }
    }

    private final List<KnownSecret> secrets;
    private final List<FieldPath> excluded;
    private final Set<PiiCategory> categories;
    private final List<Labelled> patterns;

    private Redaction(List<KnownSecret> secrets, List<FieldPath> excluded, Set<PiiCategory> categories, List<Labelled> patterns) {
        this.secrets = secrets;
        this.excluded = excluded;
        this.categories = categories;
        this.patterns = patterns;
    }

    /** Masks key-shaped text and every kind of personal data the gateway detects. */
    public static Redaction defaults() {
        return new Redaction(List.of(), List.of(), EnumSet.allOf(PiiCategory.class), List.of());
    }

    /**
     * Values that must never reach a cassette, such as the API key the
     * live adapter uses. Each is masked wherever it appears in text, and
     * a recording that still contains one is refused. A null or blank
     * value is ignored, so an unset environment variable can be passed
     * as it is.
     */
    public Redaction secrets(String... values) {
        List<KnownSecret> all = new ArrayList<>(secrets);
        Stream.of(values == null ? new String[0] : values)
                .filter(value -> value != null && !value.isBlank())
                .forEach(value -> {
                    if (value.length() < SHORTEST_SECRET) {
                        throw new IllegalArgumentException("A secret of " + value.length() + " characters is too short to mask: "
                                + "it would match ordinary text. Secrets need at least " + SHORTEST_SECRET + " characters.");
                    }
                    all.add(new KnownSecret(value));
                });
        return new Redaction(List.copyOf(all), excluded, categories, patterns);
    }

    /**
     * Fields to leave out of the cassette, as paths into an interaction:
     * {@code request.messages[*].attachments[*].data}, {@code response.id},
     * {@code request.tools}. A text value is replaced by
     * {@code [REDACTED]}; anything else is removed. An excluded request
     * field does not take part in matching.
     */
    public Redaction excludeFields(String... interactionFields) {
        List<FieldPath> all = new ArrayList<>(excluded);
        Stream.of(interactionFields).map(FieldPath::parse).forEach(path -> {
            if (!INTERACTION_PARTS.contains(path.root()) || path.belowRoot().isEmpty()) {
                throw new IllegalArgumentException("excludeFields(\"" + path + "\") must start with one of " + String.join(", ", INTERACTION_PARTS)
                        + ", as in request.messages[*].content.");
            }
            all.add(path);
        });
        return new Redaction(secrets, List.copyOf(all), categories, patterns);
    }

    /** Masks only these kinds of personal data. Keys and configured secrets are masked regardless. */
    public Redaction pii(PiiCategory... kinds) {
        Set<PiiCategory> chosen = EnumSet.of(PiiCategory.SECRET);
        chosen.addAll(List.of(kinds));
        return new Redaction(secrets, excluded, chosen, patterns);
    }

    /** Leaves personal data as it is. Keys and configured secrets are still masked. */
    public Redaction withoutPii() {
        return pii();
    }

    /** Also masks whatever this pattern matches, with placeholders {@code [LABEL_1]}, {@code [LABEL_2]} and so on. */
    public Redaction pattern(String label, Pattern pattern) {
        if (label == null || !LABEL.matcher(label).matches()) {
            throw new IllegalArgumentException(
                    "A placeholder label is upper-case letters, digits and underscores, such as CUSTOMER_ID, but is \"" + label + "\"");
        }
        List<Labelled> all = new ArrayList<>(patterns);
        all.add(new Labelled(label, Objects.requireNonNull(pattern, "pattern")));
        return new Redaction(secrets, excluded, categories, List.copyOf(all));
    }

    /** Masks an interaction's JSON in place, request first so that replay numbers a request's placeholders the same way. */
    void mask(Map<String, Object> interaction) {
        excluded.forEach(path -> path.forEach(interaction, Redaction::exclude));
        Placeholders placeholders = new Placeholders();
        placeholders.keep(interaction.get("request"));
        maskEach(interaction.get("request"), placeholders);
        ANSWER_PARTS.forEach(part -> placeholders.keep(interaction.get(part)));
        maskErrorMessage(interaction.get("error"), placeholders);
        if (interaction.get("chunks") instanceof List<?> chunks) {
            maskAcross(chunks, FieldPath.parse("content"), placeholders);
            toolCallIndexes(chunks).forEach(index -> maskAcross(toolCallsOf(chunks, index), FieldPath.parse("arguments"), placeholders));
            maskAcross(chunks, FieldPath.parse("thinking.thinking"), placeholders);
        }
        ANSWER_PARTS.forEach(part -> maskEach(interaction.get(part), placeholders));
    }

    /** A request's JSON as a recording of it would hold it. */
    @SuppressWarnings("unchecked")
    Map<String, Object> masked(Map<String, Object> request) {
        Map<String, Object> copy = (Map<String, Object>) Json.copy(request);
        excluded.stream()
                .filter(path -> path.root().equals("request"))
                .forEach(path -> path.belowRoot().orElseThrow().forEach(copy, Redaction::exclude));
        Placeholders placeholders = new Placeholders();
        placeholders.keep(copy);
        maskEach(copy, placeholders);
        return copy;
    }

    /** What is left in a finished cassette that must not be there, one entry per line of the file. */
    List<String> leaksIn(String cassetteJson) {
        List<String> leaks = new ArrayList<>();
        String[] lines = cassetteJson.split("\n", -1);
        for (int index = 0; index < lines.length; index++) {
            String line = PLACEHOLDER.matcher(lines[index]).replaceAll("");
            if (secrets.stream().anyMatch(secret -> secret.isInALineOfAFile(line))) {
                leaks.add("line " + (index + 1) + ": a configured secret value");
            } else if (secrets.stream().anyMatch(secret -> holdsPartOf(secret, line))) {
                leaks.add("line " + (index + 1) + ": part of a configured secret value (only an error message loses such a part by masking)");
            }
            if (KEY_SHAPES.stream().anyMatch(shape -> shape.matcher(line).find()) || !PiiDetector.detect(line, Set.of(PiiCategory.SECRET)).isEmpty()) {
                leaks.add("line " + (index + 1) + ": text shaped like an API key or token");
            }
        }
        return leaks;
    }

    private static boolean holdsPartOf(KnownSecret secret, String line) {
        return !(ERROR_MESSAGE_LINE.matcher(line).matches() ? secret.partsIn(line) : secret.tellingPartsIn(line)).isEmpty();
    }

    private static void exclude(FieldPath.Location location) {
        if (location.value() instanceof String) {
            location.set(EXCLUDED);
        } else {
            location.blank(EXCLUDED);
        }
    }

    @SuppressWarnings("unchecked")
    private void maskEach(Object node, Placeholders placeholders) {
        if (node instanceof Map<?, ?> map) {
            ((Map<String, Object>) map).replaceAll((key, value) -> value instanceof String text ? mask(text, placeholders) : value);
            map.values().forEach(value -> maskEach(value, placeholders));
        } else if (node instanceof List<?> list) {
            ((List<Object>) list).replaceAll(value -> value instanceof String text ? mask(text, placeholders) : value);
            list.forEach(value -> maskEach(value, placeholders));
        }
    }

    /** A provider that refuses a key often repeats its beginning or end, so an error's text loses those too. */
    @SuppressWarnings("unchecked")
    private void maskErrorMessage(Object error, Placeholders placeholders) {
        if (error instanceof Map<?, ?> map && map.get("message") instanceof String message) {
            Stream<Finding> parts = secrets.stream().flatMap(secret -> secret.partsIn(message).stream()
                    .map(part -> new Finding(part.start(), part.end(), SECRET, secret.value())));
            List<Finding> findings = withoutOverlaps(Stream.concat(everyFindingIn(message).stream(), parts));
            ((Map<String, Object>) map).put("message", spread(List.of(message), findings, placeholders).get(0));
        }
    }

    private String mask(String text, Placeholders placeholders) {
        return spread(List.of(text), withoutOverlaps(everyFindingIn(text).stream()), placeholders).get(0);
    }

    /** Masks one text that arrived as the same field of several list elements, such as the content of a stream's chunks. */
    private void maskAcross(List<?> elements, FieldPath field, Placeholders placeholders) {
        List<FieldPath.Location> pieces = new ArrayList<>();
        elements.forEach(element -> field.forEach(element, location -> {
            if (location.value() instanceof String) {
                pieces.add(location);
            }
        }));
        List<String> texts = pieces.stream().map(piece -> (String) piece.value()).toList();
        List<String> masked = spread(texts, withoutOverlaps(everyFindingIn(String.join("", texts)).stream()), placeholders);
        for (int index = 0; index < pieces.size(); index++) {
            pieces.get(index).set(masked.get(index));
        }
    }

    /**
     * Masks the text formed by joining the pieces and hands it back in
     * the same number of pieces. A placeholder goes to the piece in which
     * the masked value began; the rest of the value is dropped from the
     * pieces it ran into.
     */
    private static List<String> spread(List<String> pieces, List<Finding> findings, Placeholders placeholders) {
        String whole = String.join("", pieces);
        if (findings.isEmpty()) {
            return pieces;
        }
        List<String> masked = new ArrayList<>();
        int pieceStart = 0;
        for (String piece : pieces) {
            int pieceEnd = pieceStart + piece.length();
            StringBuilder out = new StringBuilder();
            int cursor = pieceStart;
            for (Finding finding : findings) {
                if (finding.end() <= cursor || finding.start() >= pieceEnd) {
                    continue;
                }
                if (finding.start() >= pieceStart) {
                    out.append(whole, cursor, finding.start())
                            .append(placeholders.forValue(finding.label(), finding.value()));
                }
                cursor = Math.min(pieceEnd, finding.end());
            }
            masked.add(out.append(whole, cursor, pieceEnd).toString());
            pieceStart = pieceEnd;
        }
        return masked;
    }

    private List<Finding> everyFindingIn(String text) {
        Stream<Finding> known = secrets.stream().flatMap(secret -> secret.wholeIn(text).stream()
                .map(place -> new Finding(place.start(), place.end(), SECRET, secret.value())));
        Stream<Finding> keys = KEY_SHAPES.stream().flatMap(shape -> matches(SECRET, shape, text));
        Stream<Finding> personal = PiiDetector.detect(text, categories).stream()
                .map(match -> found(match.start(), match.end(), match.category().name(), text));
        Stream<Finding> labelled = patterns.stream().flatMap(pattern -> matches(pattern.label(), pattern.pattern(), text));
        return Stream.of(known, keys, personal, labelled).flatMap(found -> found).toList();
    }

    /** The findings to replace, first to last: of two that overlap, the one that starts first, then the longer one. */
    private static List<Finding> withoutOverlaps(Stream<Finding> found) {
        List<Finding> kept = new ArrayList<>();
        found.sorted(Comparator.comparingInt(Finding::start).thenComparing(Comparator.comparingInt(Finding::end).reversed()))
                .filter(finding -> finding.end() > finding.start())
                .forEachOrdered(finding -> {
                    if (kept.isEmpty() || finding.start() >= kept.get(kept.size() - 1).end()) {
                        kept.add(finding);
                    }
                });
        return kept;
    }

    private static Stream<Finding> matches(String label, Pattern pattern, String text) {
        return pattern.matcher(text).results().map(match -> found(match.start(), match.end(), label, text));
    }

    private static Finding found(int start, int end, String label, String text) {
        return new Finding(start, end, label, text.substring(start, end));
    }

    private static List<Integer> toolCallIndexes(List<?> chunks) {
        Map<Integer, Boolean> indexes = new TreeMap<>();
        chunks.forEach(chunk -> FieldPath.parse("toolCalls[*].index").forEach(chunk, location -> {
            if (location.value() instanceof Json.Num number) {
                indexes.put(number.decimal().intValue(), true);
            }
        }));
        return List.copyOf(indexes.keySet());
    }

    private static List<Object> toolCallsOf(List<?> chunks, int index) {
        List<Object> calls = new ArrayList<>();
        chunks.forEach(chunk -> FieldPath.parse("toolCalls[*]").forEach(chunk, location -> {
            if (location.value() instanceof Map<?, ?> call && call.get("index") instanceof Json.Num number && number.decimal().intValue() == index) {
                calls.add(call);
            }
        }));
        return calls;
    }
}
