package com.aether.gateway.testkit.cassette;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One configured secret, and where a text holds it: as it is, written
 * inside JSON (and JSON inside JSON, as in a tool call's arguments), or
 * only its beginning or end, as a provider repeats a key it refused.
 */
final class KnownSecret {

    record Place(int start, int end) {
    }

    /** What a provider's error text may keep of a key is less than this many characters in a row. */
    static final int SHORTEST_PART = 6;
    private static final int SHORTEST_TELLING_PART = 12;
    private static final int JSON_LEVELS_IN_TEXT = 2;
    private static final int JSON_LEVELS_IN_A_FILE = JSON_LEVELS_IN_TEXT + 1;

    private final String value;
    private final Pattern inText;
    private final Pattern inAFile;

    KnownSecret(String value) {
        this.value = value;
        this.inText = writtenIn(value, JSON_LEVELS_IN_TEXT);
        this.inAFile = writtenIn(value, JSON_LEVELS_IN_A_FILE);
    }

    String value() {
        return value;
    }

    List<Place> wholeIn(String text) {
        return inText.matcher(text).results().map(found -> new Place(found.start(), found.end())).toList();
    }

    boolean isInALineOfAFile(String line) {
        return inAFile.matcher(line).find();
    }

    /** Runs of at least {@link #SHORTEST_PART} characters that begin or end this secret. */
    List<Place> partsIn(String text) {
        return partsIn(text, SHORTEST_PART);
    }

    /** Runs long enough to be this secret and not an ordinary word it happens to begin or end with. */
    List<Place> tellingPartsIn(String text) {
        return partsIn(text, Math.max(SHORTEST_TELLING_PART, (value.length() + 1) / 2));
    }

    private List<Place> partsIn(String text, int shortest) {
        List<Place> parts = new ArrayList<>();
        for (int at = 0; at < text.length(); at++) {
            int beginning = sameFrom(text, at);
            if (beginning >= shortest) {
                parts.add(new Place(at, at + beginning));
            }
            int ending = sameUpTo(text, at + 1);
            if (ending >= shortest) {
                parts.add(new Place(at + 1 - ending, at + 1));
            }
        }
        return parts;
    }

    private int sameFrom(String text, int start) {
        int same = 0;
        while (same < value.length() && start + same < text.length() && text.charAt(start + same) == value.charAt(same)) {
            same++;
        }
        return same;
    }

    private int sameUpTo(String text, int end) {
        int same = 0;
        while (same < value.length() && end - same > 0 && text.charAt(end - same - 1) == value.charAt(value.length() - same - 1)) {
            same++;
        }
        return same;
    }

    private static Pattern writtenIn(String value, int jsonLevels) {
        return Pattern.compile(value.chars()
                .mapToObj(character -> anyOf(spellings(String.valueOf((char) character), jsonLevels)))
                .collect(Collectors.joining()));
    }

    private static String anyOf(List<String> spellings) {
        return spellings.size() == 1 ? Pattern.quote(spellings.get(0))
                : spellings.stream().map(Pattern::quote).collect(Collectors.joining("|", "(?:", ")"));
    }

    /** Longest first, so that a match takes in every escape character that belongs to it. */
    private static List<String> spellings(String character, int jsonLevels) {
        if (Character.isLetterOrDigit(character.charAt(0)) && character.charAt(0) < 0x80) {
            return List.of(character);
        }
        return Stream.iterate(List.of(character), KnownSecret::writtenInJson).limit(jsonLevels + 1L)
                .flatMap(List::stream)
                .distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();
    }

    private static List<String> writtenInJson(List<String> texts) {
        return texts.stream().flatMap(text -> Stream.<UnaryOperator<String>>of(
                        KnownSecret::quoted,
                        plain -> quoted(plain).replace("/", "\\/"),
                        plain -> inUnicodeEscapes(plain, "%04x"),
                        plain -> inUnicodeEscapes(plain, "%04X"))
                .map(way -> way.apply(text))).distinct().toList();
    }

    private static String quoted(String text) {
        String quoted = Json.quote(text);
        return quoted.substring(1, quoted.length() - 1);
    }

    private static String inUnicodeEscapes(String text, String hexadecimal) {
        return text.length() == 1 ? "\\u" + String.format(hexadecimal, (int) text.charAt(0)) : quoted(text);
    }
}
