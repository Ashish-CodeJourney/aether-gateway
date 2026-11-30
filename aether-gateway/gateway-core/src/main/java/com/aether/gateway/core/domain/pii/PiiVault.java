package com.aether.gateway.core.domain.pii;

import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public record PiiVault(Map<String, String> originals) {

    public static final PiiVault EMPTY = new PiiVault(Map.of());

    static final Pattern PLACEHOLDER = Pattern.compile("\\[[A-Z]+(?:_[A-Z]+)*_\\d+]");

    public PiiVault {
        originals = Map.copyOf(originals);
    }

    public boolean isEmpty() {
        return originals.isEmpty();
    }

    public String restore(String text) {
        return replacePlaceholders(text, UnaryOperator.identity());
    }

    public String restoreJson(String json) {
        return replacePlaceholders(json, PiiVault::escapeJson);
    }

    private String replacePlaceholders(String text, UnaryOperator<String> encode) {
        if (text == null || isEmpty()) {
            return text;
        }
        return PLACEHOLDER.matcher(text).replaceAll(match -> Matcher.quoteReplacement(
                originals.containsKey(match.group()) ? encode.apply(originals.get(match.group())) : match.group()));
    }

    private static String escapeJson(String value) {
        StringBuilder escaped = new StringBuilder(value.length() + 8);
        value.chars().forEach(c -> escaped.append(escapeJsonChar((char) c)));
        return escaped.toString();
    }

    private static String escapeJsonChar(char c) {
        return switch (c) {
            case '"' -> "\\\"";
            case '\\' -> "\\\\";
            case '\n' -> "\\n";
            case '\r' -> "\\r";
            case '\t' -> "\\t";
            default -> c < 0x20 ? "\\u%04x".formatted((int) c) : String.valueOf(c);
        };
    }

    @Override
    public String toString() {
        return "PiiVault[entries=" + originals.size() + "]";
    }
}
