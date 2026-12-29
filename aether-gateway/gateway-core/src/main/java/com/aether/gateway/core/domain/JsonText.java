package com.aether.gateway.core.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The little JSON this module reads and writes itself, so that it needs no JSON library. */
final class JsonText {

    private JsonText() {
    }

    /** {@code value} as a JSON string, quotes included. */
    static String quoted(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2).append('"');
        value.chars().forEach(c -> out.append(escaped((char) c)));
        return out.append('"').toString();
    }

    /** Whether the text is one complete JSON value and nothing else. */
    static boolean isJson(String text) {
        return read(text).isPresent();
    }

    /** Whether the text is one complete JSON object and nothing else. */
    static boolean isObject(String text) {
        return parse(text).filter(Map.class::isInstance).isPresent();
    }

    /**
     * The JSON value the text holds: a map, a list, a string or a boolean,
     * and a number as it is written. Empty when the text is not JSON, and
     * for a {@code null}.
     */
    static Optional<Object> parse(String text) {
        return read(text).map(Value::content);
    }

    private static Optional<Value> read(String text) {
        try {
            return text == null ? Optional.empty() : Optional.of(new Reader(text).whole());
        } catch (NotJson malformed) {
            return Optional.empty();
        }
    }

    private static String escaped(char c) {
        return switch (c) {
            case '"' -> "\\\"";
            case '\\' -> "\\\\";
            case '\n' -> "\\n";
            case '\r' -> "\\r";
            case '\t' -> "\\t";
            default -> c < 0x20 ? "\\u%04x".formatted((int) c) : String.valueOf(c);
        };
    }

    private record Value(Object content) {
    }

    private static final class NotJson extends RuntimeException {
        private NotJson() {
            super(null, null, false, false);
        }
    }

    /** Reads one text, from its start to its end. */
    private static final class Reader {
        private static final int DEEPEST = 500;
        private static final Pattern NUMBER = Pattern.compile("-?(?:0|[1-9][0-9]*+)(?:\\.[0-9]++)?(?:[eE][+-]?[0-9]++)?");

        private final String text;
        private int at;

        private Reader(String text) {
            this.text = text;
        }

        private Value whole() {
            Object content = value(0);
            skipBlanks();
            if (at < text.length()) {
                throw new NotJson();
            }
            return new Value(content);
        }

        private Object value(int depth) {
            if (depth > DEEPEST) {
                throw new NotJson();
            }
            return switch (peek()) {
                case '{' -> object(depth);
                case '[' -> array(depth);
                case '"' -> string();
                case 't' -> word("true", true);
                case 'f' -> word("false", false);
                case 'n' -> word("null", null);
                default -> number();
            };
        }

        private Map<String, Object> object(int depth) {
            Map<String, Object> members = new LinkedHashMap<>();
            at++;
            if (skip('}')) {
                return members;
            }
            do {
                if (peek() != '"') {
                    throw new NotJson();
                }
                String name = string();
                require(':');
                members.put(name, value(depth + 1));
            } while (skip(','));
            require('}');
            return members;
        }

        private List<Object> array(int depth) {
            List<Object> elements = new ArrayList<>();
            at++;
            if (skip(']')) {
                return elements;
            }
            do {
                elements.add(value(depth + 1));
            } while (skip(','));
            require(']');
            return elements;
        }

        private String string() {
            StringBuilder content = new StringBuilder();
            at++;
            while (true) {
                char c = take();
                if (c == '"') {
                    return content.toString();
                }
                if (c < 0x20) {
                    throw new NotJson();
                }
                content.append(c == '\\' ? unescaped(take()) : c);
            }
        }

        private char unescaped(char c) {
            return switch (c) {
                case '"', '\\', '/' -> c;
                case 'b' -> '\b';
                case 'f' -> '\f';
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 't' -> '\t';
                case 'u' -> (char) (hex() << 12 | hex() << 8 | hex() << 4 | hex());
                default -> throw new NotJson();
            };
        }

        private int hex() {
            char c = take();
            int digit = c < 0x80 ? Character.digit(c, 16) : -1;
            if (digit < 0) {
                throw new NotJson();
            }
            return digit;
        }

        private String number() {
            Matcher number = NUMBER.matcher(text).region(at, text.length());
            if (!number.lookingAt()) {
                throw new NotJson();
            }
            at = number.end();
            return number.group();
        }

        private Object word(String word, Object meaning) {
            if (!text.startsWith(word, at)) {
                throw new NotJson();
            }
            at += word.length();
            return meaning;
        }

        private char take() {
            if (at >= text.length()) {
                throw new NotJson();
            }
            return text.charAt(at++);
        }

        private char peek() {
            skipBlanks();
            if (at >= text.length()) {
                throw new NotJson();
            }
            return text.charAt(at);
        }

        private boolean skip(char expected) {
            boolean there = peek() == expected;
            at += there ? 1 : 0;
            return there;
        }

        private void require(char expected) {
            if (!skip(expected)) {
                throw new NotJson();
            }
        }

        private void skipBlanks() {
            while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) {
                at++;
            }
        }
    }
}
