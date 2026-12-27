package com.aether.gateway.testkit.cassette;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The JSON a cassette is made of: a strict reader and a writer whose
 * output is a pure function of the value, so the same interactions always
 * produce the same bytes. Values are {@link Map} (insertion-ordered),
 * {@link List}, {@link String}, {@link Num}, {@link Boolean} and
 * {@code null}. TestKit keeps its own instead of a JSON library so that
 * it adds no dependency to a consumer's test classpath (ADR-036).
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
            return new Num(Double.toString(value));
        }

        static Num of(float value) {
            return new Num(Float.toString(value));
        }

        BigDecimal decimal() {
            return new BigDecimal(text);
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

    private static final int INDENT = 2;

    private final String text;
    private int position;

    private Json(String text) {
        this.text = text;
    }

    static Object parse(String text) {
        Json reader = new Json(text);
        reader.skipSpace();
        Object value = reader.value();
        reader.skipSpace();
        if (reader.position != text.length()) {
            throw reader.error("unexpected content after the document");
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
        value.chars().forEach(c -> {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", c));
                    } else {
                        out.append((char) c);
                    }
                }
            }
        });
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

    private Object value() {
        if (position >= text.length()) {
            throw error("unexpected end of the document");
        }
        return switch (text.charAt(position)) {
            case '{' -> object();
            case '[' -> array();
            case '"' -> string();
            case 't' -> literal("true", Boolean.TRUE);
            case 'f' -> literal("false", Boolean.FALSE);
            case 'n' -> literal("null", null);
            default -> number();
        };
    }

    private Map<String, Object> object() {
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
            String key = string();
            if (members.containsKey(key)) {
                throw error("field \"" + key + "\" appears twice");
            }
            skipSpace();
            expect(':');
            skipSpace();
            members.put(key, value());
            skipSpace();
            if (peek(',')) {
                position++;
                continue;
            }
            expect('}');
            return members;
        }
    }

    private List<Object> array() {
        position++;
        List<Object> elements = new ArrayList<>();
        skipSpace();
        if (peek(']')) {
            position++;
            return elements;
        }
        while (true) {
            skipSpace();
            elements.add(value());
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
        position++;
        StringBuilder out = new StringBuilder();
        while (position < text.length()) {
            char c = text.charAt(position++);
            if (c == '"') {
                return out.toString();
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
                default -> throw error("unknown escape \\" + escaped);
            }
        }
        throw error("a string is not closed");
    }

    private char unicodeEscape() {
        if (position + 4 > text.length()) {
            throw error("incomplete \\u escape");
        }
        try {
            char decoded = (char) Integer.parseInt(text.substring(position, position + 4), 16);
            position += 4;
            return decoded;
        } catch (NumberFormatException notHex) {
            throw error("bad \\u escape");
        }
    }

    private Object literal(String word, Object value) {
        if (!text.startsWith(word, position)) {
            throw error("unexpected character '" + text.charAt(position) + "'");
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
        if (!Num.LEXEME.matcher(lexeme).matches()) {
            position = start;
            throw error(lexeme.isEmpty() ? "unexpected character '" + text.charAt(start) + "'" : "bad number " + lexeme);
        }
        return new Num(lexeme);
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

    private SyntaxException error(String message) {
        long line = text.substring(0, Math.min(position, text.length())).chars().filter(c -> c == '\n').count() + 1;
        return new SyntaxException(message + " on line " + line);
    }
}
