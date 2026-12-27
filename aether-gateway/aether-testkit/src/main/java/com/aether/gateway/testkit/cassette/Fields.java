package com.aether.gateway.testkit.cassette;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reads the fields of one JSON object of a cassette. Reading is strict:
 * a missing or mistyped field is reported with its path, and
 * {@link #done()} refuses any field that was not asked for, so a reader
 * never drops data it does not understand.
 */
final class Fields {

    private final Map<String, Object> members;
    private final String path;
    private final Set<String> read = new HashSet<>();

    private Fields(Map<String, Object> members, String path) {
        this.members = members;
        this.path = path;
    }

    @SuppressWarnings("unchecked")
    static Fields of(Object value, String path) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new CassetteFormatException("Expected an object" + at(path) + ", but found " + Json.compact(value) + ".");
        }
        return new Fields((Map<String, Object>) map, path);
    }

    String path() {
        return path;
    }

    String pathOf(String key) {
        return path.isEmpty() ? key : path + "." + key;
    }

    boolean has(String key) {
        return members.containsKey(key);
    }

    Object raw(String key) {
        read.add(key);
        return members.get(key);
    }

    String string(String key) {
        return optionalString(key).orElseThrow(() -> missing(key));
    }

    Optional<String> optionalString(String key) {
        return optional(key, String.class, "a string");
    }

    long integer(String key) {
        return optionalInteger(key).orElseThrow(() -> missing(key));
    }

    Optional<Long> optionalInteger(String key) {
        return optional(key, Json.Num.class, "a number").map(number -> {
            try {
                return number.decimal().longValueExact();
            } catch (ArithmeticException fractional) {
                throw mistyped(key, "a whole number");
            }
        });
    }

    Optional<Double> optionalDecimal(String key) {
        return optional(key, Json.Num.class, "a number").map(number -> number.decimal().doubleValue());
    }

    boolean flag(String key) {
        return optionalFlag(key).orElseThrow(() -> missing(key));
    }

    Optional<Boolean> optionalFlag(String key) {
        return optional(key, Boolean.class, "true or false");
    }

    Fields object(String key) {
        return optionalObject(key).orElseThrow(() -> missing(key));
    }

    Optional<Fields> optionalObject(String key) {
        return optional(key, Map.class, "an object").map(member -> Fields.of(member, pathOf(key)));
    }

    /** The elements of an array field; an absent field is an empty array. */
    @SuppressWarnings("unchecked")
    List<Object> list(String key) {
        return (List<Object>) optional(key, List.class, "an array").orElse(List.of());
    }

    List<String> strings(String key) {
        List<Object> elements = list(key);
        if (elements.stream().anyMatch(element -> !(element instanceof String))) {
            throw mistyped(key, "an array of strings");
        }
        return elements.stream().map(String.class::cast).toList();
    }

    String elementPath(String key, int index) {
        return pathOf(key) + "[" + index + "]";
    }

    void done() {
        List<String> unknown = members.keySet().stream().filter(key -> !read.contains(key)).toList();
        if (!unknown.isEmpty()) {
            throw new CassetteFormatException("Unknown field " + unknown.stream().map(Json::quote).collect(Collectors.joining(", "))
                    + at(path) + ". Cassette format version " + Cassette.FORMAT_VERSION
                    + " has no such field; a format that adds one carries a higher version.");
        }
    }

    CassetteFormatException mistyped(String key, String expected) {
        return new CassetteFormatException("Field \"" + key + "\"" + at(path) + " must be " + expected + ".");
    }

    CassetteFormatException invalid(String problem) {
        return new CassetteFormatException(problem + at(path) + ".");
    }

    private CassetteFormatException missing(String key) {
        return new CassetteFormatException("Missing field \"" + key + "\"" + at(path) + ".");
    }

    private <T> Optional<T> optional(String key, Class<T> type, String expected) {
        read.add(key);
        Object value = members.get(key);
        if (value == null) {
            return Optional.empty();
        }
        if (!type.isInstance(value)) {
            throw mistyped(key, expected);
        }
        return Optional.of(type.cast(value));
    }

    private static String at(String path) {
        return path.isEmpty() ? " at the top level" : " at " + path;
    }
}
