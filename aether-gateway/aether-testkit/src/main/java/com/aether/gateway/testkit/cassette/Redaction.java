package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.testkit.cassette.Search.Finding;
import com.aether.gateway.testkit.cassette.Search.Labelled;

import java.util.ArrayList;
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
 * <p>Of a configured secret, no field of a cassette holds a run of
 * twelve or more characters, and the text of a provider's error none of
 * six or more, because a provider that refuses a key often repeats part
 * of it. A secret shorter than twelve characters is masked where all of
 * it appears. Upper and lower case count as the same, and a secret is
 * also recognised written inside JSON, encoded for a URL, and in
 * base64, alone or as HTTP's Basic authentication sends it with a user
 * name.
 *
 * <p>Masking rewrites what was written by a person, a model or a tool,
 * and the arguments of a tool call, including a text a provider
 * streamed in pieces. In a text that is JSON, what is masked is masked
 * inside its strings, so that it is JSON of the same shape. A
 * placeholder already in a text is not searched. Masking never changes
 * the words of the format and names: roles, finish reasons, types, ids,
 * model, provider and tool names, field names, and numbers. When the
 * session closes, every field of the finished cassette is searched once
 * more, those included, for the same runs and for key-shaped text, and
 * if any is left nothing is written ({@link CassetteSecretException}).
 *
 * <p>What masking does not find:
 * <ul>
 *   <li>Short pieces: a secret of fewer than 6 characters is ignored,
 *       and a run of fewer than 12 characters of a longer one stays. In
 *       the text of a provider's error a run of fewer than 6 stays,
 *       such as the last four characters a provider shows of a
 *       key.</li>
 *   <li>Names: they are never rewritten. A secret of 6 to 11 characters
 *       that is also the name of a tool or a model, a call id or a
 *       value of a schema's enum stays; one of 12 or more refuses the
 *       file. The name of a field inside a JSON text is masked for a
 *       secret of 12 or more and for personal data, and keeps a shorter
 *       secret.</li>
 *   <li>Numbers in JSON: they are never rewritten. A numeric secret of
 *       fewer than 12 characters stays where it is a JSON number, and
 *       so does personal data; a secret of 12 or more refuses the
 *       file.</li>
 *   <li>Other transformations: HTML entities, hexadecimal, a secret
 *       broken up by spaces or invisible characters, or written
 *       backwards.</li>
 *   <li>Pieces in different places: a run is searched within each
 *       field, joined across the chunks of one streamed field, and not
 *       across two messages.</li>
 *   <li>JSON inside other text, such as in a Markdown code block or a
 *       provider's error: it is masked as text, and may not be JSON
 *       afterwards.</li>
 * </ul>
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

    private static final String EXCLUDED = Search.EXCLUDED;
    private static final String SECRET_IN_A_NAME = "[SECRET]";
    private static final String BETWEEN_THE_PARTS_OF_A_NAME = ".[]";
    private static final List<String> INTERACTION_PARTS = List.of("request", "response", "error", "chunks");
    private static final String REQUEST = "request";
    private static final List<String> ANSWER_PARTS = List.of("error", "response", "chunks");
    private static final Set<Passage.Kind> MASKED = EnumSet.of(Passage.Kind.FREE, Passage.Kind.ARGUMENTS, Passage.Kind.ERROR);
    private static final Pattern LABEL = Pattern.compile("[A-Z][A-Z0-9_]*");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\[([A-Z][A-Z0-9_]*)_(\\d{1,8})]");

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
    private final Search search;
    private final Pattern ownPlaceholders;

    private Redaction(KnownSecrets secrets, List<FieldPath> excluded, Set<PiiCategory> categories, List<Labelled> patterns) {
        this.search = Search.of(secrets, categories, patterns);
        this.ownPlaceholders = search.ownPlaceholders();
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

    /** The placeholders in a text that this redaction can have put into an answer, and nothing that is only written like one. */
    List<String> placeholdersIn(String text) {
        Stream<String> masked = ownPlaceholders.matcher(text).results().map(MatchResult::group);
        return Stream.concat(masked, leavesOutPartOfAnAnswer() && text.contains(EXCLUDED) ? Stream.of(EXCLUDED) : Stream.empty()).distinct().toList();
    }

    private boolean leavesOutPartOfAnAnswer() {
        return excluded.stream().anyMatch(path -> ANSWER_PARTS.contains(path.root()));
    }

    /** Masks the texts it is given as if they were one: a secret has the same placeholder in each. */
    UnaryOperator<String> inOneMessage() {
        Search credentials = search.forCredentials();
        Placeholders placeholders = new Placeholders();
        return text -> {
            placeholders.keep(text);
            return spread(List.of(text), credentials.in(text, Passage.Kind.ERROR), placeholders).getFirst();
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

    /** A name can hold a secret itself, as that of a setting for each key does: that part of it is left out. */
    private Set<String> nameable(Set<String> settings) {
        return settings.stream().map(this::withoutSecretParts).collect(Collectors.toCollection(TreeSet::new));
    }

    private String withoutSecretParts(String setting) {
        StringBuilder named = new StringBuilder(setting);
        search.forCredentials().in(setting, Passage.Kind.FREE).reversed().forEach(found -> {
            int start = found.start();
            while (start > 0 && BETWEEN_THE_PARTS_OF_A_NAME.indexOf(named.charAt(start - 1)) < 0) {
                start--;
            }
            int end = found.end();
            while (end < named.length() && BETWEEN_THE_PARTS_OF_A_NAME.indexOf(named.charAt(end)) < 0) {
                end++;
            }
            named.replace(start, end, SECRET_IN_A_NAME);
        });
        return named.toString();
    }

    /** A request's JSON as a recording of it would hold it, and the names of the settings whose values are masked in it. */
    record MaskedRequest(Map<String, Object> json, Set<String> settings) {
    }

    Map<String, Object> masked(Map<String, Object> request) {
        return maskedRequest(request).json();
    }

    /** A recorded request, which is masked already and must not be again, without the fields that are left out now. */
    @SuppressWarnings("unchecked")
    Map<String, Object> withoutExcluded(Map<String, Object> request) {
        Map<String, Object> copy = (Map<String, Object>) Json.copy(request);
        excluded.stream()
                .filter(path -> path.root().equals(REQUEST))
                .forEach(path -> path.belowRoot().orElseThrow().forEach(copy, Redaction::exclude));
        return copy;
    }

    MaskedRequest maskedRequest(Map<String, Object> request) {
        Map<String, Object> copy = withoutExcluded(request);
        Placeholders placeholders = new Placeholders();
        placeholders.keep(copy);
        maskIn(REQUEST, Map.of(REQUEST, copy), placeholders);
        return new MaskedRequest(copy, nameable(placeholders.settings));
    }

    private void maskIn(String part, Map<String, Object> interaction, Placeholders placeholders) {
        if (interaction.containsKey(part)) {
            Passage.of(interaction.get(part), part).stream()
                    .filter(passage -> MASKED.contains(passage.kind()))
                    .forEach(passage -> mask(passage, placeholders));
        }
    }

    private void mask(Passage passage, Placeholders placeholders) {
        List<Finding> findings = search.in(passage.text(), passage.kind());
        if (findings.isEmpty()) {
            return;
        }
        List<String> masked = spread(passage.texts(), findings, placeholders);
        if (passage.kind() != Passage.Kind.ERROR && !JsonText.stillJson(passage.text(), String.join("", masked))) {
            throw new CassetteSecretException("Masking would break the JSON at " + passage.path() + ": two of its fields have names that are the same "
                    + "once they are masked. Take the secrets out of the names, or leave the field out with Redaction.excludeFields(...).");
        }
        findings.stream().filter(Finding::configured).forEach(finding -> placeholders.settings.addAll(secrets.settingsOf(finding.value())));
        passage.rewrite(masked);
    }

    /** What is left in a finished cassette that must not be there, one entry for each place, by its line in the file. */
    @SuppressWarnings("unchecked")
    List<String> leaksIn(String cassetteJson) {
        Json.Document cassette = Json.read(cassetteJson);
        return Passage.of((Map<String, Object>) cassette.value()).stream()
                .flatMap(passage -> search.leftIn(passage.text(), passage.kind()).stream().map(leak -> "line " + lineOf(passage.path(), cassette) + ": " + leak))
                .distinct()
                .toList();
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
}
