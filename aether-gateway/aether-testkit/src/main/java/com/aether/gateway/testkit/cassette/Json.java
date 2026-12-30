package com.aether.gateway.testkit.cassette;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The JSON a cassette is made of: a strict reader and a writer whose
 * output is a pure function of the value, so the same interactions always
 * produce the same bytes. Values are {@link Map} (insertion-ordered),
 * {@link List}, {@link String}, {@link Num}, {@link Boolean} and
 * {@code null}. TestKit keeps its own instead of a JSON library so that
 * it adds no dependency to a consumer's test classpath.
 *
 * <p>The reader accepts the JSON grammar of RFC 8259 and nothing more,
 * with three limits of its own: a field may appear only once in an
 * object, containers nest at most {@value #MAX_DEPTH} deep, and a
 * number's exponent has at most four digits. Every refusal names the
 * line and column. The writer escapes control characters and unpaired
 * surrogates, so its output is always valid UTF-8 and reads back to the
 * same value.
 */
final class Json {

    /** A number, kept as it was written so that reading and writing a file does not reformat it. */
    static final class Num {
        private static final Pattern LEXEME = Pattern.compile("-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?");

        private final String text;

        private Num(String text) {
            this.text = text;
        }

        static Num of(long value) {
            return new Num(Long.toString(value));
        }

        static Num of(double value) {
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException("JSON has no number for " + value);
            }
            return new Num(Double.toString(value));
        }

        static Num of(float value) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("JSON has no number for " + value);
            }
            return new Num(Float.toString(value));
        }

        BigDecimal decimal() {
            return new BigDecimal(text);
        }

        /** The nearest double, sign of zero included, which a {@link BigDecimal} would lose. */
        double doubleValue() {
            return Double.parseDouble(text);
        }

        float floatValue() {
            return Float.parseFloat(text);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Num number && decimal().compareTo(number.decimal()) == 0;
        }

        @Override
        public int hashCode() {
            return decimal().stripTrailingZeros().hashCode();
        }

        @Override
        public String toString() {
            return text;
        }
    }

    static final class SyntaxException extends RuntimeException {
        SyntaxException(String message) {
            super(message);
        }
    }

    /** Where a value begins in the text it was read from, both counted from 1. */
    record Position(int line, int column) {
        @Override
        public String toString() {
            return "line " + line + ", column " + column;
        }
    }

    /**
     * A parsed document and where each of its values is. A position is
     * keyed by the value's path, written as a cassette error writes it:
     * {@code interactions[0].request.model}, and the empty string for
     * the document itself. A field's position is that of its name. The
     * numbers of an array have none, so that an embedding vector costs
     * nothing to locate.
     */
    record Document(Object value, Map<String, Position> positions) {
    }

    /** How deep objects and arrays may nest. Far beyond any cassette, and well within the stack. */
    static final int MAX_DEPTH = 200;

    private static final int INDENT = 2;
    private static final int LONGEST_EXPONENT = 4;
    private static final Pattern EXPONENT = Pattern.compile("[eE][+-]?(\\d+)$");

    private final String text;
    private final int maxDepth;
    private final Map<String, Position> positions;
    private final boolean fieldsMayRepeat;
    private int position;
    private int depth;
    private int[] lineStarts;

    private Json(String text, int maxDepth, Map<String, Position> positions) {
        this(text, maxDepth, positions, false);
    }

    private Json(String text, int maxDepth, Map<String, Position> positions, boolean fieldsMayRepeat) {
        this.fieldsMayRepeat = fieldsMayRepeat;
        this.text = text;
        this.maxDepth = maxDepth;
        this.positions = positions;
    }

    static Object parse(String text) {
        return parse(text, MAX_DEPTH);
    }

    /** Parses a document that will itself be nested inside another, so that the whole stays within {@link #MAX_DEPTH}. */
    static Object parse(String text, int maxDepth) {
        return new Json(text, maxDepth, null).document();
    }

    /** Whether a text somebody else wrote is JSON. The grammar lets a field appear twice, and some do. */
    static boolean isValid(String text, boolean fieldsMayRepeat) {
        try {
            new Json(text, MAX_DEPTH, null, fieldsMayRepeat).document();
            return true;
        } catch (SyntaxException invalid) {
            return false;
        }
    }

    static Document read(String text) {
        Map<String, Position> positions = new HashMap<>();
        return new Document(new Json(text, MAX_DEPTH, positions).document(), positions);
    }

    private Object document() {
        skipSpace();
        Object value = value(positions == null ? null : "");
        skipSpace();
        if (position != text.length()) {
            throw error("unexpected content after the document");
        }
        return value;
    }

    /** The value on several lines, two spaces per level; a container holding only scalars stays on one line. */
    static String pretty(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value, 0);
        return out.toString();
    }

    static String compact(Object value) {
        if (value instanceof Map<?, ?> map) {
            return map.entrySet().stream()
                    .map(entry -> quote((String) entry.getKey()) + ":" + compact(entry.getValue()))
                    .collect(Collectors.joining(",", "{", "}"));
        }
        if (value instanceof List<?> list) {
            return list.stream().map(Json::compact).collect(Collectors.joining(",", "[", "]"));
        }
        return scalar(value);
    }

    /** The same value with the keys of every object in alphabetical order. */
    static Object sorted(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> ordered = new LinkedHashMap<>();
            new TreeMap<>(map).forEach((key, member) -> ordered.put((String) key, sorted(member)));
            return ordered;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(Json::sorted).collect(Collectors.toCollection(ArrayList::new));
        }
        return value;
    }

    static Object copy(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copied = new LinkedHashMap<>();
            map.forEach((key, member) -> copied.put((String) key, copy(member)));
            return copied;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(Json::copy).collect(Collectors.toCollection(ArrayList::new));
        }
        return value;
    }

    static boolean isContainer(Object value) {
        return value instanceof Map || value instanceof List;
    }

    static String quote(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2).append('"');
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    boolean pair = Character.isHighSurrogate(c) && index + 1 < value.length() && Character.isLowSurrogate(value.charAt(index + 1));
                    if (pair) {
                        out.append(c).append(value.charAt(++index));
                    } else if (c < 0x20 || Character.isSurrogate(c)) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    private static String scalar(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String string) {
            return quote(string);
        }
        if (value instanceof Num || value instanceof Boolean) {
            return value.toString();
        }
        throw new IllegalArgumentException("not a JSON value: " + value.getClass().getName());
    }

    private static void write(StringBuilder out, Object value, int depth) {
        if (value instanceof Map<?, ?> map) {
            writeObject(out, map, depth);
        } else if (value instanceof List<?> list) {
            writeArray(out, list, depth);
        } else {
            out.append(scalar(value));
        }
    }

    private static void writeObject(StringBuilder out, Map<?, ?> map, int depth) {
        if (map.isEmpty()) {
            out.append("{}");
            return;
        }
        if (holdsOnlyScalars(map.values())) {
            out.append(map.entrySet().stream()
                    .map(entry -> quote((String) entry.getKey()) + ": " + scalar(entry.getValue()))
                    .collect(Collectors.joining(", ", "{ ", " }")));
            return;
        }
        out.append("{\n");
        int written = 0;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            out.append(" ".repeat((depth + 1) * INDENT)).append(quote((String) entry.getKey())).append(": ");
            write(out, entry.getValue(), depth + 1);
            out.append(++written < map.size() ? ",\n" : "\n");
        }
        out.append(" ".repeat(depth * INDENT)).append('}');
    }

    private static void writeArray(StringBuilder out, List<?> list, int depth) {
        if (holdsOnlyScalars(list)) {
            out.append(list.stream().map(Json::scalar).collect(Collectors.joining(", ", "[", "]")));
            return;
        }
        out.append("[\n");
        int written = 0;
        for (Object element : list) {
            out.append(" ".repeat((depth + 1) * INDENT));
            write(out, element, depth + 1);
            out.append(++written < list.size() ? ",\n" : "\n");
        }
        out.append(" ".repeat(depth * INDENT)).append(']');
    }

    private static boolean holdsOnlyScalars(Collection<?> members) {
        return members.stream().noneMatch(Json::isContainer);
    }

    private Object value(String path) {
        if (position >= text.length()) {
            throw error("unexpected end of the document");
        }
        char first = text.charAt(position);
        boolean number = first == '-' || (first >= '0' && first <= '9');
        if (positions != null && !number) {
            positions.putIfAbsent(path, here());
        }
        return switch (first) {
            case '{' -> nested(() -> object(path));
            case '[' -> nested(() -> array(path));
            case '"' -> string();
            case 't' -> literal("true", Boolean.TRUE);
            case 'f' -> literal("false", Boolean.FALSE);
            case 'n' -> literal("null", null);
            default -> number();
        };
    }

    private <T> T nested(Supplier<T> container) {
        if (depth == maxDepth) {
            throw error("nested more than " + maxDepth + " levels deep");
        }
        depth++;
        T read = container.get();
        depth--;
        return read;
    }

    private Map<String, Object> object(String path) {
        position++;
        Map<String, Object> members = new LinkedHashMap<>();
        skipSpace();
        if (peek('}')) {
            position++;
            return members;
        }
        while (true) {
            skipSpace();
            if (!peek('"')) {
                throw error("expected a field name");
            }
            int keyAt = position;
            String key = string();
            if (!fieldsMayRepeat && members.containsKey(key)) {
                position = keyAt;
                throw error("field " + quote(key) + " appears twice");
            }
            String memberPath = path == null ? null : path.isEmpty() ? key : path + "." + key;
            if (positions != null) {
                positions.put(memberPath, positionOf(keyAt));
            }
            skipSpace();
            expect(':');
            skipSpace();
            members.put(key, value(memberPath));
            skipSpace();
            if (peek(',')) {
                position++;
                continue;
            }
            expect('}');
            return members;
        }
    }

    private List<Object> array(String path) {
        position++;
        List<Object> elements = new ArrayList<>();
        skipSpace();
        if (peek(']')) {
            position++;
            return elements;
        }
        while (true) {
            skipSpace();
            elements.add(value(path == null ? null : path + "[" + elements.size() + "]"));
            skipSpace();
            if (peek(',')) {
                position++;
                continue;
            }
            expect(']');
            return elements;
        }
    }

    private String string() {
        int openedAt = position++;
        StringBuilder out = new StringBuilder();
        while (position < text.length()) {
            char c = text.charAt(position++);
            if (c == '"') {
                return out.toString();
            }
            if (c < 0x20) {
                position--;
                throw error(String.format("control character U+%04X in a string must be written as an escape", (int) c));
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (position >= text.length()) {
                break;
            }
            char escaped = text.charAt(position++);
            switch (escaped) {
                case '"', '\\', '/' -> out.append(escaped);
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'u' -> out.append(unicodeEscape());
                default -> {
                    position -= 2;
                    throw error("unknown escape \\" + escaped);
                }
            }
        }
        position = openedAt;
        throw error("a string is not closed");
    }

    private char unicodeEscape() {
        String digits = text.substring(position, Math.min(position + 4, text.length()));
        if (digits.length() < 4 || !digits.chars().allMatch(digit -> Character.digit(digit, 16) >= 0)) {
            position -= 2;
            throw error("\\u must be followed by four hexadecimal digits");
        }
        position += 4;
        return (char) Integer.parseInt(digits, 16);
    }

    private Object literal(String word, Object value) {
        if (!text.startsWith(word, position)) {
            throw unexpectedCharacter();
        }
        position += word.length();
        return value;
    }

    private Num number() {
        int start = position;
        while (position < text.length() && "+-0123456789.eE".indexOf(text.charAt(position)) >= 0) {
            position++;
        }
        String lexeme = text.substring(start, position);
        position = start;
        if (lexeme.isEmpty()) {
            throw unexpectedCharacter();
        }
        if (!Num.LEXEME.matcher(lexeme).matches()) {
            throw error("bad number " + lexeme);
        }
        Matcher exponent = EXPONENT.matcher(lexeme);
        if (exponent.find() && exponent.group(1).length() > LONGEST_EXPONENT) {
            throw error("number " + lexeme + " has an exponent of more than four digits");
        }
        position = start + lexeme.length();
        return new Num(lexeme);
    }

    private SyntaxException unexpectedCharacter() {
        char c = text.charAt(position);
        if (c == '\ufeff') {
            return error("unexpected character U+FEFF (a byte order mark; save the file without one)");
        }
        return error("unexpected character " + (c > 0x20 && c < 0x7f ? "'" + c + "'" : String.format("U+%04X", (int) c)));
    }

    private boolean peek(char c) {
        return position < text.length() && text.charAt(position) == c;
    }

    private void expect(char c) {
        if (!peek(c)) {
            throw error("expected '" + c + "'");
        }
        position++;
    }

    private void skipSpace() {
        while (position < text.length() && " \t\r\n".indexOf(text.charAt(position)) >= 0) {
            position++;
        }
    }

    private Position here() {
        return positionOf(position);
    }

    private Position positionOf(int offset) {
        if (lineStarts == null) {
            lineStarts = IntStream.concat(IntStream.of(0), IntStream.range(0, text.length()).filter(index -> text.charAt(index) == '\n').map(index -> index + 1))
                    .toArray();
        }
        int end = Math.min(offset, text.length());
        int found = Arrays.binarySearch(lineStarts, end);
        int line = found >= 0 ? found : -found - 2;
        return new Position(line + 1, end - lineStarts[line] + 1);
    }

    private SyntaxException error(String message) {
        return new SyntaxException(message + " at " + here());
    }
}
