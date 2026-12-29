package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiDetector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What of a text is to be masked, and what must not be left of it.
 *
 * <p>A placeholder in a text is not searched: a secret can be a word that
 * placeholders are made of. In a text that is JSON the strings are
 * searched one by one, as they read without their escapes, and what is
 * found lies inside one string, so that it is JSON of the same shape with
 * the finding replaced.
 */
record Search(KnownSecrets secrets, Set<PiiCategory> categories, List<Labelled> patterns, Pattern placeholders) {

    /** Text the user of the TestKit wants masked, with the label of its placeholders. */
    record Labelled(String label, Pattern pattern) {
    }

    /** {@code value} is what gets a placeholder: for a configured secret, the secret itself, however the text spells it. */
    record Finding(int start, int end, String label, String value, boolean configured) {

        /** Both as one, which takes its placeholder from the configured secret, or else from the longer one. */
        Finding and(Finding other) {
            boolean others = configured == other.configured ? other.end - other.start > end - start : other.configured;
            Finding named = others ? other : this;
            return new Finding(Math.min(start, other.start), Math.max(end, other.end), named.label, named.value, named.configured);
        }

        Finding at(int from, int to) {
            return new Finding(from, to, label, value, configured);
        }
    }

    static final String SECRET = "SECRET";
    static final String EXCLUDED = "[REDACTED]";

    private static final char NOT_PART_OF_ANYTHING = '\u0000';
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
    private static final String A_SECRET = "a configured secret value";
    private static final String PART_OF_ONE = "part of a configured secret value";
    private static final String LIKE_A_KEY = "text shaped like an API key or token";

    static Search of(KnownSecrets secrets, Set<PiiCategory> categories, List<Labelled> patterns) {
        return new Search(secrets, categories, patterns, Pattern.compile(numbered(EnumSet.allOf(PiiCategory.class), patterns) + "|" + Pattern.quote(EXCLUDED)));
    }

    private static String numbered(Set<PiiCategory> categories, List<Labelled> patterns) {
        return Stream.concat(categories.stream().map(Enum::name), patterns.stream().map(Labelled::label)).distinct()
                .map(Pattern::quote).collect(Collectors.joining("|", "\\[(?:", ")_\\d{1,8}]"));
    }

    /** The placeholders this search has values replaced with, which are fewer than those it leaves alone. */
    Pattern ownPlaceholders() {
        return Pattern.compile(numbered(categories, patterns));
    }

    /** The same placeholders, but only configured secrets and what is shaped like a key are looked for. */
    Search forCredentials() {
        return new Search(secrets, EnumSet.of(PiiCategory.SECRET), List.of(), placeholders);
    }

    /** What to replace in a text, first to last. */
    List<Finding> in(String text, Passage.Kind kind) {
        return jsonIn(text, kind).map(json -> inJson(json, text)).orElseGet(() -> inText(text, kind));
    }

    /** What must not be in a text of a finished cassette, in words that do not repeat it. */
    List<String> leftIn(String text, Passage.Kind kind) {
        return jsonIn(text, kind).map(json -> leftInJson(json, text)).orElseGet(() -> leftInText(text, kind)).stream().distinct().toList();
    }

    private static Optional<JsonText> jsonIn(String text, Passage.Kind kind) {
        return kind == Passage.Kind.FREE || kind == Passage.Kind.ARGUMENTS ? JsonText.of(text) : Optional.empty();
    }

    private List<Finding> inJson(JsonText json, String text) {
        Stream<Finding> inStrings = json.tokens().stream().filter(token -> token.kind() != JsonText.Kind.NUMBER).flatMap(this::inString);
        Stream<Finding> acrossStrings = patterns.stream().flatMap(pattern -> matches(pattern.label(), pattern.pattern(), text))
                .filter(found -> json.tokens().stream().noneMatch(token -> token.holds(found.start(), found.end())))
                .flatMap(found -> json.tokens().stream()
                        .filter(token -> token.kind() == JsonText.Kind.VALUE && token.reachedBy(found.start(), found.end()))
                        .map(token -> inside(token, found)));
        return united(Stream.concat(inStrings, acrossStrings));
    }

    private Stream<Finding> inString(JsonText.Token string) {
        Reading read = Reading.ofAStringInJson(string.raw());
        List<Finding> found = string.kind() == JsonText.Kind.VALUE
                ? in(read.text(), Passage.Kind.FREE)
                : inText(read.text(), Passage.Kind.FREE).stream().filter(finding -> !finding.configured() || !couldBeAWord(finding.value())).toList();
        return Stream.concat(
                found.stream().map(finding -> finding.at(string.start() + read.start(finding.start()), string.start() + read.end(finding.end() - 1))),
                writtenWithItsBackslash(string).map(place -> inside(string, asFinding(place).at(string.start() + place.start(), string.start() + place.end()))));
    }

    /** A secret with a backslash in it, written as it is, reads as another text when that is taken for an escape. */
    private Stream<KnownSecrets.Place> writtenWithItsBackslash(JsonText.Token string) {
        return string.raw().indexOf('\\') < 0 ? Stream.empty()
                : secrets.runsIn(string.raw(), KnownSecrets.SHORTEST_TELLING_RUN).stream()
                        .filter(place -> place.secret().indexOf('\\') >= 0 && string.raw().substring(place.start(), place.end()).indexOf('\\') >= 0);
    }

    /** The part of a finding that is in this string, without cutting an escape in two. */
    private static Finding inside(JsonText.Token string, Finding found) {
        return Reading.ofAStringInJson(string.raw())
                .around(Math.max(0, found.start() - string.start()), Math.min(string.raw().length(), found.end() - string.start()))
                .map(range -> found.at(string.start() + range.start(), string.start() + range.end()))
                .orElseGet(() -> found.at(string.start(), string.start()));
    }

    private List<Finding> inText(String text, Passage.Kind kind) {
        String searched = withoutPlaceholders(text);
        Stream<Finding> known = secretsIn(text, searched, kind).stream().map(Search::asFinding);
        Stream<Finding> keys = KEY_SHAPES.stream().flatMap(shape -> matches(SECRET, shape, searched));
        Stream<Finding> personal = PiiDetector.detect(searched, categories).stream()
                .map(match -> new Finding(match.start(), match.end(), match.category().name(), match.value(), false));
        Stream<Finding> labelled = patterns.stream().flatMap(pattern -> matches(pattern.label(), pattern.pattern(), searched));
        List<MatchResult> kept = placeholders.matcher(text).results().toList();
        return united(Stream.of(known, keys, personal, labelled).flatMap(found -> found).flatMap(found -> without(kept, found, text)));
    }

    /** A pattern that takes anything can begin or end in the middle of a placeholder, and one inside it is nothing that was in the text. */
    private static Stream<Finding> without(List<MatchResult> placeholders, Finding found, String text) {
        int start = found.start();
        int end = found.end();
        for (MatchResult placeholder : placeholders) {
            if (placeholder.start() <= start && end <= placeholder.end()) {
                return Stream.empty();
            }
            if (placeholder.start() < start && start < placeholder.end()) {
                start = placeholder.end();
            }
            if (placeholder.start() < end && end < placeholder.end()) {
                end = placeholder.start();
            }
        }
        if (start >= end) {
            return Stream.empty();
        }
        return Stream.of(found.configured() ? found.at(start, end) : new Finding(start, end, found.label(), text.substring(start, end), false));
    }

    private List<String> leftInJson(JsonText json, String text) {
        Stream<String> inTokens = json.tokens().stream().flatMap(token -> switch (token.kind()) {
            case NUMBER -> leftInText(token.raw(), Passage.Kind.NUMBER).stream();
            case NAME -> leftInText(Reading.ofAStringInJson(token.raw()).text(), Passage.Kind.STRUCTURE).stream();
            case VALUE -> Stream.concat(leftIn(Reading.ofAStringInJson(token.raw()).text(), Passage.Kind.FREE).stream(),
                    writtenWithItsBackslash(token).map(Search::said));
        });
        Stream<String> acrossTokens = secretsIn(text, withoutPlaceholders(text), Passage.Kind.FREE).stream()
                .filter(place -> json.tokens().stream().noneMatch(token -> token.holds(place.start(), place.end())))
                .map(Search::said);
        return Stream.concat(inTokens, acrossTokens).toList();
    }

    private List<String> leftInText(String text, Passage.Kind kind) {
        String searched = withoutPlaceholders(text);
        List<KnownSecrets.Place> places = secretsIn(text, searched, kind);
        Stream<String> known = places.isEmpty() ? Stream.empty() : Stream.of(places.stream().anyMatch(KnownSecrets.Place::whole) ? A_SECRET : PART_OF_ONE);
        return Stream.concat(known, kind != Passage.Kind.NUMBER && keyShaped(searched) ? Stream.of(LIKE_A_KEY) : Stream.empty()).toList();
    }

    private static boolean keyShaped(String text) {
        return KEY_SHAPES.stream().anyMatch(shape -> shape.matcher(text).find()) || !PiiDetector.detect(text, Set.of(PiiCategory.SECRET)).isEmpty();
    }

    private static String said(KnownSecrets.Place place) {
        return place.whole() ? A_SECRET : PART_OF_ONE;
    }

    private String withoutPlaceholders(String text) {
        return placeholders.matcher(text).replaceAll(held -> String.valueOf(NOT_PART_OF_ANYTHING).repeat(held.end() - held.start()));
    }

    /**
     * Where a text holds a configured secret or too much of one. A secret
     * of fewer than twelve characters can also be a word of the format or
     * the name of an argument, which is then left as it is.
     */
    private List<KnownSecrets.Place> secretsIn(String text, String searched, Passage.Kind kind) {
        int shortest = kind == Passage.Kind.ERROR ? KnownSecrets.SHORTEST_RUN : KnownSecrets.SHORTEST_TELLING_RUN;
        List<KnownSecrets.Place> places = Stream.concat(secrets.runsIn(searched, shortest).stream(), aroundPlaceholders(text, searched, shortest)).toList();
        return switch (kind) {
            case FREE, ERROR -> places;
            case STRUCTURE, NUMBER -> places.stream().filter(place -> !couldBeAWord(place.secret())).toList();
            case ARGUMENTS -> places.stream().allMatch(place -> !couldBeAWord(place.secret())) ? places : withoutNames(places, text);
        };
    }

    /** Of a secret that has the text of a placeholder in it. */
    private Stream<KnownSecrets.Place> aroundPlaceholders(String text, String searched, int shortest) {
        if (searched.equals(text) || secrets.noneHolds(placeholders)) {
            return Stream.empty();
        }
        List<MatchResult> held = placeholders.matcher(text).results().toList();
        return secrets.runsIn(text, shortest).stream().filter(place -> held.stream().anyMatch(placeholder ->
                place.start() <= placeholder.start() && place.end() >= placeholder.end() && place.end() - place.start() > placeholder.end() - placeholder.start()));
    }

    private static boolean couldBeAWord(String secret) {
        return secret.length() < KnownSecrets.SHORTEST_TELLING_RUN;
    }

    private static List<KnownSecrets.Place> withoutNames(List<KnownSecrets.Place> places, String unfinishedJson) {
        List<MatchResult> names = STRING_IN_JSON.matcher(unfinishedJson).results().filter(string -> string.group(2) != null).toList();
        return places.stream()
                .filter(place -> !couldBeAWord(place.secret())
                        || names.stream().noneMatch(name -> place.start() >= name.start(1) && place.end() <= name.end(1)))
                .toList();
    }

    private static Finding asFinding(KnownSecrets.Place place) {
        return new Finding(place.start(), place.end(), SECRET, place.secret(), true);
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
        return pattern.matcher(text).results().map(match -> new Finding(match.start(), match.end(), label, match.group(), false));
    }
}
