package com.aether.gateway.testkit.cassette;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * One way to read a text: as it is written, or with its JSON or URL
 * escapes undone, once or several times over. Each character knows which
 * part of the written text it stands for.
 */
final class Reading {

    /** JSON in a string in JSON, sent as a parameter of a URL, is three. */
    private static final int ESCAPED_OVER = 3;

    private final char[] characters;
    private final int[] starts;
    private final int[] ends;
    private final int length;

    private Reading(char[] characters, int[] starts, int[] ends, int length) {
        this.characters = characters;
        this.starts = starts;
        this.ends = ends;
        this.length = length;
    }

    /** The text as it is first, then every other way to read it that says something else. */
    static List<Reading> of(String text) {
        List<Reading> readings = new ArrayList<>(List.of(asWritten(text)));
        List<Reading> last = readings;
        for (int times = 0; times < ESCAPED_OVER; times++) {
            last = last.stream().flatMap(reading -> Stream.<UnaryOperator<Reading>>of(Reading::withoutJsonEscapes, Reading::withoutUrlEscapes)
                            .map(way -> way.apply(reading))
                            .filter(undone -> undone != reading))
                    .toList();
            readings.addAll(last);
        }
        return readings;
    }

    /** What stands between the quotes of a string in JSON, without its escapes. */
    static Reading ofAStringInJson(String raw) {
        return asWritten(raw).withoutJsonEscapes();
    }

    /** From here to there in the written text. */
    record Range(int start, int end) {
    }

    /** This range of the written text, made longer where it begins or ends inside an escape. Empty when nothing is in it. */
    Optional<Range> around(int writtenStart, int writtenEnd) {
        int first = 0;
        while (first < length && ends[first] <= writtenStart) {
            first++;
        }
        int last = length - 1;
        while (last >= first && starts[last] >= writtenEnd) {
            last--;
        }
        return first > last ? Optional.empty() : Optional.of(new Range(starts[first], ends[last]));
    }

    String text() {
        return new String(characters, 0, length);
    }

    /** Where the character at this position begins in the written text. */
    int start(int at) {
        return starts[at];
    }

    /** Where the character at this position ends in the written text. */
    int end(int at) {
        return ends[at];
    }

    private static Reading asWritten(String text) {
        int[] starts = new int[text.length()];
        int[] ends = new int[text.length()];
        for (int at = 0; at < text.length(); at++) {
            starts[at] = at;
            ends[at] = at + 1;
        }
        return new Reading(text.toCharArray(), starts, ends, text.length());
    }

    private Reading withoutJsonEscapes() {
        if (!has('\\')) {
            return this;
        }
        Writer undone = new Writer();
        for (int at = 0; at < length; at++) {
            if (characters[at] != '\\' || at + 1 == length) {
                undone.add(characters[at], at, at);
                continue;
            }
            int unicode = characters[at + 1] == 'u' ? hexadecimal(at + 2, 4) : -1;
            int escape = "\"\\/bfnrt".indexOf(characters[at + 1]);
            if (unicode >= 0) {
                undone.add((char) unicode, at, at + 5);
                at += 5;
            } else if (escape >= 0) {
                undone.add("\"\\/\b\f\n\r\t".charAt(escape), at, at + 1);
                at++;
            } else {
                undone.add(characters[at], at, at);
            }
        }
        return undone.changed ? undone.reading() : this;
    }

    private Reading withoutUrlEscapes() {
        if (!has('%')) {
            return this;
        }
        Writer undone = new Writer();
        for (int at = 0; at < length; at++) {
            int octets = octetsOfACharacter(at);
            if (octets == 0) {
                undone.add(characters[at], at, at);
                continue;
            }
            byte[] encoded = new byte[octets];
            for (int octet = 0; octet < octets; octet++) {
                encoded[octet] = (byte) hexadecimal(at + octet * 3 + 1, 2);
            }
            int last = at + octets * 3 - 1;
            for (char character : new String(encoded, StandardCharsets.UTF_8).toCharArray()) {
                undone.add(character, at, last);
            }
            at = last;
        }
        return undone.changed ? undone.reading() : this;
    }

    /** How many {@code %XX} from here make one character in UTF-8; 0 when there is none. */
    private int octetsOfACharacter(int at) {
        int first = characters[at] == '%' ? hexadecimal(at + 1, 2) : -1;
        if (first < 0) {
            return 0;
        }
        int octets = first >= 0xF0 ? 4 : first >= 0xE0 ? 3 : first >= 0xC0 ? 2 : 1;
        for (int octet = 1; octet < octets; octet++) {
            int next = at + octet * 3;
            if (next >= length || characters[next] != '%' || hexadecimal(next + 1, 2) < 0) {
                return 1;
            }
        }
        return octets;
    }

    private int hexadecimal(int from, int digits) {
        if (from + digits > length) {
            return -1;
        }
        int value = 0;
        for (int at = from; at < from + digits; at++) {
            int digit = Character.digit(characters[at], 16);
            if (digit < 0) {
                return -1;
            }
            value = value * 16 + digit;
        }
        return value;
    }

    private boolean has(char sought) {
        for (int at = 0; at < length; at++) {
            if (characters[at] == sought) {
                return true;
            }
        }
        return false;
    }

    /** Collects the characters of a reading of this one. */
    private final class Writer {
        private char[] written = new char[length];
        private int[] from = new int[length];
        private int[] to = new int[length];
        private int size;
        private boolean changed;

        void add(char character, int first, int last) {
            if (size == written.length) {
                written = Arrays.copyOf(written, size * 2);
                from = Arrays.copyOf(from, size * 2);
                to = Arrays.copyOf(to, size * 2);
            }
            written[size] = character;
            from[size] = starts[first];
            to[size++] = ends[last];
            changed |= last > first;
        }

        Reading reading() {
            return new Reading(written, from, to, size);
        }
    }
}
