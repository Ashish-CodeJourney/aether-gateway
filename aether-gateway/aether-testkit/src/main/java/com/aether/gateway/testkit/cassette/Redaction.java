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
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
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
 * <p>Of a configured secret, a cassette holds no run of twelve or more
 * characters taken from anywhere in it, and the text of a provider's
 * error no run of six or more, because a provider that refuses a key
 * often repeats part of it. A secret shorter than twelve characters is
 * masked where all of it appears. Upper and lower case count as the same,
 * and a secret is also recognised written inside JSON, encoded for a URL,
 * and in base64, alone or as HTTP's Basic authentication sends it with a
 * user name. What can remain is a shorter run: up to eleven characters of
 * a secret in a prompt or an answer, up to five in an error, such as the
 * last four a provider shows of a key.
 *
 * <p>Masking rewrites what was written by a person, a model or a tool,
 * and the arguments of a tool call, including a text a provider streamed
 * in pieces. It never changes the words of the format and names: roles,
 * finish reasons, types, ids, model, provider and tool names, field
 * names, and numbers. When the session closes, the finished cassette is
 * searched once more, those included, for the same runs and for
 * key-shaped text, and if any is left nothing is written
 * ({@link CassetteSecretException}). There, a secret shorter than twelve
 * characters is not looked for, as it may be an ordinary word, except
 * that no number may be one.
 *
 * <p>HTTP headers are never part of a cassette: it holds the gateway's
 * request and response types, which have none.
 *
 * <p>Instances are immutable; every method returns a new one.
 */
public final class Redaction {

    /** How every placeholder of a secret begins. */
    static final String SECRET_PLACEHOLDER = "[SECRET_";

    /** A configured secret has at least this many characters; a shorter one would match ordinary text. */
    public static final int SHORTEST_SECRET = 6;

    private static final String EXCLUDED = "[REDACTED]";
    private static final String SECRET = "SECRET";
    private static final List<String> INTERACTION_PARTS = List.of("request", "response", "error", "chunks");
    private static final String REQUEST = "request";
    private static final List<String> ANSWER_PARTS = List.of("error", "response", "chunks");
    private static final Set<Passage.Kind> MASKED = EnumSet.of(Passage.Kind.FREE, Passage.Kind.ARGUMENTS, Passage.Kind.ERROR);
    private static final Pattern LABEL = Pattern.compile("[A-Z][A-Z0-9_]*");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\[([A-Z][A-Z0-9_]*)_(\\d{1,8})]");
    private static final String NOT_PART_OF_ANYTHING = "\u0000";
    private static final Pattern STRING_IN_JSON = Pattern.compile("\"((?:[^\"\\\\]++|\\\\.)*+)\"(\\s*+:)?", Pattern.DOTALL);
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

    /** {@code value} is what gets a placeholder: for a configured secret, the secret itself, however the text spells it. */
    private record Finding(int start, int end, String label, String value, boolean configured) {

        /** Both as one, which takes its placeholder from the configured secret, or else from the longer one. */
        Finding and(Finding other) {
            boolean others = configured == other.configured ? other.end - other.start > end - start : other.configured;
            Finding named = others ? other : this;
            return new Finding(Math.min(start, other.start), Math.max(end, other.end), named.label, named.value, named.configured);
        }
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
        private final Set<String> settings = new TreeSet<>();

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

    private final KnownSecrets secrets;
    private final List<FieldPath> excluded;
    private final Set<PiiCategory> categories;
    private final List<Labelled> patterns;

    private Redaction(KnownSecrets secrets, List<FieldPath> excluded, Set<PiiCategory> categories, List<Labelled> patterns) {
        this.secrets = secrets;
        this.excluded = excluded;
        this.categories = categories;
        this.patterns = patterns;
    }

    /** Masks key-shaped text and every kind of personal data the gateway detects. */
    public static Redaction defaults() {
        return new Redaction(KnownSecrets.none(), List.of(), EnumSet.allOf(PiiCategory.class), List.of());
    }

    /**
     * Values that must never reach a cassette, such as the API key the
     * live adapter uses. Each is masked wherever it appears in text, and
     * a recording that still contains one is refused. A null or blank
     * value is ignored, so an unset environment variable can be passed
     * as it is.
     */
    public Redaction secrets(String... values) {
        return withSecrets(Set.of(), values);
    }

    /**
     * As {@link #secrets}, for the value of a setting of the application.
     * A cassette the value was masked in keeps the setting's name, never
     * its value, so that a mismatch on a machine where the setting is
     * another one can say what was masked.
     */
    public Redaction secretOf(String setting, String value) {
        return withSecrets(setting == null ? Set.of() : Set.of(setting), value);
    }

    private Redaction withSecrets(Set<String> settings, String... values) {
        List<String> given = Stream.of(values == null ? new String[0] : values).filter(value -> value != null && !value.isBlank()).toList();
        given.stream().filter(value -> value.length() < SHORTEST_SECRET).findFirst().ifPresent(value -> {
            throw new IllegalArgumentException("A secret of " + value.length() + " characters is too short to mask: "
                    + "it would match ordinary text. Secrets need at least " + SHORTEST_SECRET + " characters.");
        });
        return new Redaction(secrets.and(given, settings), excluded, categories, patterns);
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

    /**
     * This failure as a test may show it, in its report and in a log. When
     * its text, or that of a cause, holds a configured secret, a run of six
     * or more characters of one, or text shaped like a key, this is a
     * stand-in with the same stack traces that prints the name of the
     * original and the text with placeholders. Otherwise it is the failure
     * itself. Personal data stays.
     */
    public Throwable withoutSecrets(Throwable failure) {
        return ToldFailure.of(failure, inOneMessage());
    }

    /** Masks the texts it is given as if they were one: a secret has the same placeholder in each. */
    UnaryOperator<String> inOneMessage() {
        Redaction credentialsOnly = new Redaction(secrets, List.of(), EnumSet.of(PiiCategory.SECRET), List.of());
        Placeholders placeholders = new Placeholders();
        return text -> {
            placeholders.keep(text);
            return spread(List.of(text), credentialsOnly.findingsIn(text, Passage.Kind.ERROR), placeholders).getFirst();
        };
    }

    /**
     * Masks an interaction's JSON in place, request first so that replay
     * numbers a request's placeholders the same way. Gives the names of
     * the settings whose values it masked.
     */
    Set<String> mask(Map<String, Object> interaction) {
        excluded.forEach(path -> path.forEach(interaction, Redaction::exclude));
        Placeholders placeholders = new Placeholders();
        placeholders.keep(interaction.get(REQUEST));
        maskIn(REQUEST, interaction, placeholders);
        ANSWER_PARTS.forEach(part -> placeholders.keep(interaction.get(part)));
        ANSWER_PARTS.forEach(part -> maskIn(part, interaction, placeholders));
        return nameable(placeholders.settings);
    }

    /** Without a name that holds a secret itself, as that of a setting for each key can. */
    private Set<String> nameable(Set<String> settings) {
        return settings.stream().filter(name -> secretsIn(name, Passage.Kind.ERROR).isEmpty()).collect(Collectors.toCollection(TreeSet::new));
    }

    /** A request's JSON as a recording of it would hold it, and the names of the settings whose values are masked in it. */
    record MaskedRequest(Map<String, Object> json, Set<String> settings) {
    }

    Map<String, Object> masked(Map<String, Object> request) {
        return maskedRequest(request).json();
    }

    @SuppressWarnings("unchecked")
    MaskedRequest maskedRequest(Map<String, Object> request) {
        Map<String, Object> copy = (Map<String, Object>) Json.copy(request);
        excluded.stream()
                .filter(path -> path.root().equals(REQUEST))
                .forEach(path -> path.belowRoot().orElseThrow().forEach(copy, Redaction::exclude));
        Placeholders placeholders = new Placeholders();
        placeholders.keep(copy);
        maskIn(REQUEST, Map.of(REQUEST, copy), placeholders);
        return new MaskedRequest(copy, nameable(placeholders.settings));
    }

    private void maskIn(String part, Map<String, Object> interaction, Placeholders placeholders) {
        if (interaction.containsKey(part)) {
            Passage.of(interaction.get(part), part).stream()
                    .filter(passage -> MASKED.contains(passage.kind()))
                    .forEach(passage -> {
                        List<Finding> findings = findingsIn(passage.text(), passage.kind());
                        findings.stream().filter(Finding::configured).forEach(finding -> placeholders.settings.addAll(secrets.settingsOf(finding.value())));
                        passage.rewrite(spread(passage.texts(), findings, placeholders));
                    });
        }
    }

    /** What is left in a finished cassette that must not be there, one entry for each place, by its line in the file. */
    @SuppressWarnings("unchecked")
    List<String> leaksIn(String cassetteJson) {
        Json.Document cassette = Json.read(cassetteJson);
        List<Object> interactions = (List<Object>) ((Map<String, Object>) cassette.value()).get("interactions");
        return IntStream.range(0, interactions.size()).boxed()
                .flatMap(index -> Passage.of((Map<String, Object>) interactions.get(index)).stream()
                        .flatMap(passage -> leaksIn(passage).map(leak -> "line " + lineOf("interactions[" + index + "]." + passage.path(), cassette) + ": " + leak)))
                .distinct()
                .toList();
    }

    private Stream<String> leaksIn(Passage passage) {
        String text = PLACEHOLDER.matcher(passage.text()).replaceAll(NOT_PART_OF_ANYTHING);
        List<KnownSecrets.Place> places = secretsIn(text, passage.kind());
        boolean whole = places.stream().anyMatch(KnownSecrets.Place::whole)
                || passage.kind() == Passage.Kind.NUMBER && passage.texts().stream().anyMatch(secrets::isOne);
        Stream<String> known = whole ? Stream.of("a configured secret value")
                : places.isEmpty() ? Stream.empty() : Stream.of("part of a configured secret value");
        boolean keyShaped = passage.kind() != Passage.Kind.NUMBER
                && (KEY_SHAPES.stream().anyMatch(shape -> shape.matcher(text).find()) || !PiiDetector.detect(text, Set.of(PiiCategory.SECRET)).isEmpty());
        return Stream.concat(known, keyShaped ? Stream.of("text shaped like an API key or token") : Stream.empty());
    }

    /** The line of the place itself, or of what it is in: the numbers of an array have no line of their own. */
    private static int lineOf(String path, Json.Document cassette) {
        Json.Position position = cassette.positions().get(path);
        return position != null ? position.line()
                : lineOf(path.substring(0, Math.max(path.lastIndexOf('.'), path.lastIndexOf('['))), cassette);
    }

    private static void exclude(FieldPath.Location location) {
        if (location.value() instanceof String) {
            location.set(EXCLUDED);
        } else {
            location.blank(EXCLUDED);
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

    private List<Finding> findingsIn(String text, Passage.Kind kind) {
        Stream<Finding> known = secretsIn(text, kind).stream()
                .map(place -> new Finding(place.start(), place.end(), SECRET, place.secret(), true));
        Stream<Finding> keys = KEY_SHAPES.stream().flatMap(shape -> matches(SECRET, shape, text));
        Stream<Finding> personal = PiiDetector.detect(text, categories).stream()
                .map(match -> found(match.start(), match.end(), match.category().name(), text));
        Stream<Finding> labelled = patterns.stream().flatMap(pattern -> matches(pattern.label(), pattern.pattern(), text));
        return united(Stream.of(known, keys, personal, labelled).flatMap(found -> found));
    }

    /**
     * Where a text holds a configured secret or too much of one. A secret
     * of fewer than twelve characters can also be a word of the format or
     * the name of an argument, which is then left as it is.
     */
    private List<KnownSecrets.Place> secretsIn(String text, Passage.Kind kind) {
        List<KnownSecrets.Place> places = secrets.runsIn(text, kind == Passage.Kind.ERROR ? KnownSecrets.SHORTEST_RUN : KnownSecrets.SHORTEST_TELLING_RUN);
        return switch (kind) {
            case FREE, ERROR -> places;
            case STRUCTURE, NUMBER -> places.stream().filter(place -> !couldBeAWord(place)).toList();
            case ARGUMENTS -> places.stream().allMatch(place -> !couldBeAWord(place)) ? places : withoutNames(places, text);
        };
    }

    private static boolean couldBeAWord(KnownSecrets.Place place) {
        return place.secret().length() < KnownSecrets.SHORTEST_TELLING_RUN;
    }

    private static List<KnownSecrets.Place> withoutNames(List<KnownSecrets.Place> places, String json) {
        List<MatchResult> names = STRING_IN_JSON.matcher(json).results().filter(string -> string.group(2) != null).toList();
        return places.stream()
                .filter(place -> !couldBeAWord(place)
                        || names.stream().noneMatch(name -> place.start() >= name.start(1) && place.end() <= name.end(1)))
                .toList();
    }

    /** The parts of a text to replace, first to last. Findings that overlap become one, so that no end of either is left. */
    private static List<Finding> united(Stream<Finding> found) {
        List<Finding> united = new ArrayList<>();
        found.filter(finding -> finding.end() > finding.start()).sorted(Comparator.comparingInt(Finding::start)).forEachOrdered(finding -> {
            if (united.isEmpty() || finding.start() >= united.getLast().end()) {
                united.add(finding);
            } else {
                united.set(united.size() - 1, united.getLast().and(finding));
            }
        });
        return united;
    }

    private static Stream<Finding> matches(String label, Pattern pattern, String text) {
        return pattern.matcher(text).results().map(match -> found(match.start(), match.end(), label, text));
    }

    private static Finding found(int start, int end, String label, String text) {
        return new Finding(start, end, label, text.substring(start, end), false);
    }
}
