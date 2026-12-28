package com.aether.gateway.core.domain;

/** The little JSON this module writes itself, so that it needs no JSON library. */
final class JsonText {

    private JsonText() {
    }

    /** {@code value} as a JSON string, quotes included. */
    static String quoted(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2).append('"');
        value.chars().forEach(c -> out.append(escaped((char) c)));
        return out.append('"').toString();
    }

    /** Whether the text has the outline of a JSON object. It is not parsed. */
    static boolean looksLikeAnObject(String text) {
        return text != null && text.strip().startsWith("{") && text.strip().endsWith("}");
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
}
