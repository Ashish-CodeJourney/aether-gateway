package com.aether.gateway.testkit.cassette;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** A text that is a JSON object, array or string, and where in it the strings, the names of fields and the numbers are. */
record JsonText(List<Token> tokens) {

    enum Kind { NAME, VALUE, NUMBER }

    /** From {@code start} to {@code end} without the quotes; {@code raw} is what stands there. */
    record Token(Kind kind, int start, int end, String raw) {
        boolean holds(int from, int to) {
            return from >= start && to <= end;
        }

        boolean reachedBy(int from, int to) {
            return from < end && to > start;
        }
    }

    /** Empty for any other text, which includes one that is only a number: a person can write that too. */
    static Optional<JsonText> of(String text) {
        return isJson(text) ? Optional.of(new JsonText(tokensOf(text))) : Optional.empty();
    }

    /** Whether a reader takes {@code after} as it took {@code before}: one that knew every field knows them still. */
    static boolean stillJson(String before, String after) {
        return !isJson(before) || Json.isValid(after, !Json.isValid(before, false));
    }

    private static boolean isJson(String text) {
        int first = 0;
        while (first < text.length() && Character.isWhitespace(text.charAt(first))) {
            first++;
        }
        return first < text.length() && "{[\"".indexOf(text.charAt(first)) >= 0 && Json.isValid(text, true);
    }

    private static List<Token> tokensOf(String json) {
        List<Token> tokens = new ArrayList<>();
        int at = 0;
        while (at < json.length()) {
            char first = json.charAt(at);
            int end = at + 1;
            if (first == '"') {
                while (json.charAt(end) != '"') {
                    end += json.charAt(end) == '\\' ? 2 : 1;
                }
                tokens.add(new Token(isName(json, end + 1) ? Kind.NAME : Kind.VALUE, at + 1, end, json.substring(at + 1, end)));
                end++;
            } else if (first == '-' || first >= '0' && first <= '9') {
                while (end < json.length() && "+-.eE0123456789".indexOf(json.charAt(end)) >= 0) {
                    end++;
                }
                tokens.add(new Token(Kind.NUMBER, at, end, json.substring(at, end)));
            }
            at = end;
        }
        return tokens;
    }

    private static boolean isName(String json, int afterTheString) {
        int next = afterTheString;
        while (next < json.length() && Character.isWhitespace(json.charAt(next))) {
            next++;
        }
        return next < json.length() && json.charAt(next) == ':';
    }
}
