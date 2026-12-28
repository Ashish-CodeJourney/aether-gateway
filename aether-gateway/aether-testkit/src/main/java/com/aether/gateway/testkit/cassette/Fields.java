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
    private final Map<String, Json.Position> positions;
    private final int version;
    private final Set<String> read = new HashSet<>();

    private Fields(Map<String, Object> members, String path, Map<String, Json.Position> positions, int version) {
        this.members = members;
        this.path = path;
        this.positions = positions;
        this.version = version;
    }

    /** The fields of a value that was not read from a file, so that an error can name a path but no position. */
    static Fields of(Object value, String path) {
        return of(value, path, Map.of(), Cassette.FORMAT_VERSION);
    }

    @SuppressWarnings("unchecked")
    static Fields of(Object value, String path, Map<String, Json.Position> positions, int version) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new CassetteFormatException("Expected an object" + at(path, path, positions) + ", but found " + Json.compact(value) + ".");
        }
        return new Fields((Map<String, Object>) map, path, positions, version);
    }

    /** The fields of a value inside this one, such as an element of one of its arrays. */
    Fields within(Object value, String valuePath) {
        return of(value, valuePath, positions, version);
    }

    /** Whether the format version being read has what version {@code introduced} added. */
    boolean reads(int introduced) {
        return version >= introduced;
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

    int smallInteger(String key) {
        return optionalSmallInteger(key).orElseThrow(() -> missing(key));
    }

    /** A whole number that fits an {@code int}; one that does not is refused instead of being cut down. */
    Optional<Integer> optionalSmallInteger(String key) {
        return optional(key, Json.Num.class, "a number").map(number -> {
            try {
                return number.decimal().intValueExact();
            } catch (ArithmeticException unfit) {
                throw mistyped(key, number.decimal().stripTrailingZeros().scale() > 0
                        ? "a whole number"
                        : "a whole number between " + Integer.MIN_VALUE + " and " + Integer.MAX_VALUE);
            }
        });
    }

    /** Every member of this object, which must all be whole numbers. */
    Map<String, Integer> smallIntegers() {
        return members.keySet().stream().collect(Collectors.toMap(key -> key, this::smallInteger));
    }

    Optional<Double> optionalDecimal(String key) {
        return optional(key, Json.Num.class, "a number").map(Json.Num::doubleValue);
    }

    /** The numbers of an array field. */
    List<Json.Num> numbers(String key) {
        List<Object> elements = list(key);
        if (elements.stream().anyMatch(element -> !(element instanceof Json.Num))) {
            throw mistyped(key, "an array of numbers");
        }
        return elements.stream().map(Json.Num.class::cast).toList();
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
        return optional(key, Map.class, "an object").map(member -> within(member, pathOf(key)));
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
                    + at(path, pathOf(unknown.get(0)), positions) + ". Cassette format version " + version
                    + " has no such field; a format that adds one carries a higher version.");
        }
    }

    CassetteFormatException mistyped(String key, String expected) {
        return new CassetteFormatException("Field \"" + key + "\"" + at(path, pathOf(key), positions) + " must be " + expected + ".");
    }

    CassetteFormatException invalid(String problem) {
        return new CassetteFormatException(problem + here() + ".");
    }

    /** {@code " at <path> (line L, column C)"} for this object, to end a message with. */
    String here() {
        return at(path, path, positions);
    }

    private CassetteFormatException missing(String key) {
        return new CassetteFormatException("Missing field \"" + key + "\"" + here() + ".");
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

    /** Names the object a problem is in, and the line and column of the value it is about when the document came from a file. */
    private static String at(String path, String about, Map<String, Json.Position> positions) {
        Json.Position position = positions.get(about);
        return (path.isEmpty() ? " at the top level" : " at " + path) + (position == null ? "" : " (" + position + ")");
    }
}
