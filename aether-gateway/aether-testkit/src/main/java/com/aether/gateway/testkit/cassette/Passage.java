package com.aether.gateway.testkit.cassette;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * One text of an interaction's JSON and where it is. What a provider
 * streamed in pieces is one text in as many places. Masking and the last
 * check before a cassette is written go through the same passages, so
 * that neither looks at a text the other does not see.
 */
record Passage(Kind kind, String path, List<FieldPath.Location> pieces, List<String> texts) {

    enum Kind {
        /** What a person, a model or a tool wrote. */
        FREE,
        /** The arguments of a tool call: JSON, as text. */
        ARGUMENTS,
        /** What a provider says about a failure. */
        ERROR,
        /** A word of the format, or a name the application is written with: never changed. A field's name is one. */
        STRUCTURE,
        NUMBER
    }

    private static final Set<String> STRUCTURE = Set.of("provider", "operation", "end", "ignoredParameters", "model", "role", "toolCallId", "id", "type", "name",
            "kind", "mediaType", "cacheControl", "toolChoice", "finishReason", "object", "servedBy", "servedModel", "failoverChain", "code", "exception");
    private static final Set<String> SCHEMAS = Set.of("tools", "schema");
    private static final Set<String> SCHEMAS_BY_NAME = Set.of("properties", "$defs", "definitions", "patternProperties");
    private static final Set<String> TEXT_OF_A_SCHEMA = Set.of("description", "title", "default", "example", "examples", "$comment");
    private static final Set<String> THINKING = Set.of("thinking", "signature", "data");
    private static final String CHUNKS = "chunks";
    private static final String VECTOR = "vector";

    String text() {
        return String.join("", texts);
    }

    /** The passages of a whole cassette: whatever field it has, whether it is known here or not. */
    static List<Passage> of(Map<String, Object> cassette) {
        Walk walk = new Walk();
        walk.object(cassette, "");
        return walk.found;
    }

    /** The passages of one part of an interaction, such as its request. */
    static List<Passage> of(Object part, String name) {
        Walk walk = new Walk();
        walk.value(new FieldPath.Location(Map.of(name, part), name), name, name);
        return walk.found;
    }

    private static final class Walk {

        private final List<Passage> found = new ArrayList<>();

        void object(Map<?, ?> members, String path) {
            members.forEach((key, value) -> {
                String name = (String) key;
                String at = path.isEmpty() ? name : path + "." + name;
                nameOfAField(name, at);
                value(new FieldPath.Location(members, name), name, at);
            });
        }

        void value(FieldPath.Location location, String name, String path) {
            Object value = location.value();
            if (value instanceof String text) {
                add(kindOf(name, path), path, location, text);
            } else if (value instanceof Json.Num number) {
                add(Kind.NUMBER, path, location, number.toString());
            } else if (STRUCTURE.contains(name)) {
                everything(Kind.STRUCTURE, location, path);
            } else if (SCHEMAS.contains(name)) {
                elements(value, path, this::schema);
            } else if (name.equals(VECTOR) && value instanceof List<?> numbers) {
                found.add(new Passage(Kind.NUMBER, path, List.of(), numbers.stream().map(String::valueOf).toList()));
            } else if (name.equals(CHUNKS) && value instanceof List<?> chunks) {
                chunks(chunks, path);
            } else if (value instanceof Map<?, ?> map) {
                object(map, path);
            } else if (value instanceof List<?> list) {
                IntStream.range(0, list.size()).forEach(index -> value(new FieldPath.Location(list, index), name, path + "[" + index + "]"));
            }
        }

        private static Kind kindOf(String name, String path) {
            if (STRUCTURE.contains(name)) {
                return Kind.STRUCTURE;
            }
            if (name.equals("arguments")) {
                return Kind.ARGUMENTS;
            }
            return path.endsWith("error.message") ? Kind.ERROR : Kind.FREE;
        }

        /** A schema's words are its own; what describes a parameter to the model is text. */
        private void schema(FieldPath.Location location, String path) {
            switch (location.value()) {
                case Map<?, ?> map -> map.forEach((key, value) -> {
                    String name = (String) key;
                    String at = path + "." + name;
                    FieldPath.Location member = new FieldPath.Location(map, name);
                    nameOfAField(name, at);
                    if (SCHEMAS_BY_NAME.contains(name) && value instanceof Map<?, ?> named) {
                        named.forEach((parameter, its) -> {
                            nameOfAField((String) parameter, at + "." + parameter);
                            schema(new FieldPath.Location(named, parameter), at + "." + parameter);
                        });
                    } else if (TEXT_OF_A_SCHEMA.contains(name)) {
                        everything(Kind.FREE, member, at);
                    } else {
                        schema(member, at);
                    }
                });
                case List<?> list -> IntStream.range(0, list.size()).forEach(index ->
                        schema(new FieldPath.Location(list, index), path + "[" + index + "]"));
                case null, default -> everything(Kind.STRUCTURE, location, path);
            }
        }

        private void elements(Object value, String path, BiConsumer<FieldPath.Location, String> visitor) {
            if (value instanceof List<?> list) {
                IntStream.range(0, list.size()).forEach(index -> {
                    FieldPath.Location element = new FieldPath.Location(list, index);
                    String at = path + "[" + index + "]";
                    if (element.value() instanceof String notJson) {
                        add(Kind.FREE, at, element, notJson);
                    } else {
                        visitor.accept(element, at);
                    }
                });
            } else if (value instanceof Map<?, ?>) {
                visitor.accept(new FieldPath.Location(Map.of("", value), ""), path);
            }
        }

        private void everything(Kind kind, FieldPath.Location location, String path) {
            switch (location.value()) {
                case String text -> add(kind, path, location, text);
                case Json.Num number -> add(Kind.NUMBER, path, location, number.toString());
                case Map<?, ?> map -> map.keySet().forEach(key -> {
                    nameOfAField((String) key, path + "." + key);
                    everything(kind, new FieldPath.Location(map, key), path + "." + key);
                });
                case List<?> list -> IntStream.range(0, list.size()).forEach(index ->
                        everything(kind, new FieldPath.Location(list, index), path + "[" + index + "]"));
                case null, default -> {
                }
            }
        }

        /** The text, the arguments of each tool call and the reasoning are read across the chunks, the rest of a chunk as it is. */
        private void chunks(List<?> chunks, String path) {
            Map<String, List<Passage>> streamed = new LinkedHashMap<>();
            Walk within = new Walk();
            IntStream.range(0, chunks.size()).forEach(index -> within.value(new FieldPath.Location(chunks, index), "", path + "[" + index + "]"));
            for (Passage passage : within.found) {
                String field = streamedField(passage);
                if (field == null) {
                    found.add(passage);
                } else {
                    streamed.computeIfAbsent(field, unseen -> new ArrayList<>()).add(passage);
                }
            }
            streamed.values().forEach(pieces -> found.add(new Passage(pieces.getFirst().kind(), pieces.getFirst().path(),
                    pieces.stream().flatMap(piece -> piece.pieces().stream()).toList(),
                    pieces.stream().flatMap(piece -> piece.texts().stream()).toList())));
        }

        private static String streamedField(Passage passage) {
            if (passage.pieces().isEmpty() || passage.kind() == Kind.NUMBER || passage.kind() == Kind.STRUCTURE) {
                return null;
            }
            FieldPath.Location location = passage.pieces().getFirst();
            if (passage.kind() == Kind.ARGUMENTS) {
                return "arguments of " + ((Map<?, ?>) location.container()).get("index");
            }
            return passage.path().endsWith(".thinking." + location.key()) && THINKING.contains(location.key())
                    ? "thinking." + location.key()
                    : location.key().toString();
        }

        private void nameOfAField(String name, String path) {
            found.add(new Passage(Kind.STRUCTURE, path, List.of(), List.of(name)));
        }

        private void add(Kind kind, String path, FieldPath.Location location, String text) {
            found.add(new Passage(kind, path, List.of(location), List.of(text)));
        }
    }

    /** Puts these texts in the places of the old ones. */
    void rewrite(List<String> replacements) {
        IntStream.range(0, pieces.size())
                .filter(index -> !replacements.get(index).equals(texts.get(index)))
                .forEach(index -> pieces.get(index).set(replacements.get(index)));
    }

    /** For a test that fails: which passage, and never what it says. */
    @Override
    public String toString() {
        return kind + " at " + path + pieces.stream().skip(1).map(piece -> "+").collect(Collectors.joining());
    }
}
