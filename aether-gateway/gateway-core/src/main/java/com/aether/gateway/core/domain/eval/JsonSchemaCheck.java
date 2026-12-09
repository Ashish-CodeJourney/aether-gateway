package com.aether.gateway.core.domain.eval;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Issue #30: checks a parsed JSON value against the commonly used subset of
 * JSON Schema: {@code type} (one or a list), {@code properties},
 * {@code required}, {@code additionalProperties: false}, {@code items} and
 * {@code enum}. Other keywords are ignored. Reports the first violation with
 * its JSON path.
 */
final class JsonSchemaCheck {

    private JsonSchemaCheck() {
    }

    static Optional<String> violation(Map<?, ?> schema, Object value, String path) {
        Object type = schema.get("type");
        if (type != null && !typeMatches(type, value)) {
            return Optional.of(path + ": expected " + describe(type));
        }
        if (schema.get("enum") instanceof List<?> allowed && allowed.stream().noneMatch(a -> same(a, value))) {
            return Optional.of(path + ": not one of the allowed values");
        }
        if (value instanceof Map<?, ?> object) {
            return objectViolation(schema, object, path);
        }
        if (value instanceof List<?> list && schema.get("items") instanceof Map<?, ?> items) {
            return IntStream.range(0, list.size())
                    .mapToObj(i -> violation(items, list.get(i), path + "[" + i + "]"))
                    .flatMap(Optional::stream)
                    .findFirst();
        }
        return Optional.empty();
    }

    private static Optional<String> objectViolation(Map<?, ?> schema, Map<?, ?> object, String path) {
        List<?> required = schema.get("required") instanceof List<?> r ? r : List.of();
        Optional<String> missing = required.stream()
                .filter(name -> !object.containsKey(name))
                .findFirst()
                .map(name -> path + ": missing required property \"" + name + "\"");
        if (missing.isPresent()) {
            return missing;
        }
        Map<?, ?> properties = schema.get("properties") instanceof Map<?, ?> p ? p : Map.of();
        if (Boolean.FALSE.equals(schema.get("additionalProperties"))) {
            Optional<String> extra = object.keySet().stream()
                    .filter(name -> !properties.containsKey(name))
                    .findFirst()
                    .map(name -> path + ": unexpected property \"" + name + "\"");
            if (extra.isPresent()) {
                return extra;
            }
        }
        return properties.entrySet().stream()
                .filter(property -> object.containsKey(property.getKey()) && property.getValue() instanceof Map<?, ?>)
                .map(property -> violation((Map<?, ?>) property.getValue(), object.get(property.getKey()), path + "." + property.getKey()))
                .flatMap(Optional::stream)
                .findFirst();
    }

    private static boolean typeMatches(Object type, Object value) {
        if (type instanceof List<?> types) {
            return types.stream().anyMatch(t -> typeMatches(t, value));
        }
        return switch (String.valueOf(type)) {
            case "object" -> value instanceof Map;
            case "array" -> value instanceof List;
            case "string" -> value instanceof String;
            case "boolean" -> value instanceof Boolean;
            case "null" -> value == MiniJson.NULL;
            case "number" -> value instanceof BigDecimal;
            case "integer" -> value instanceof BigDecimal n && n.stripTrailingZeros().scale() <= 0;
            default -> true;
        };
    }

    private static String describe(Object type) {
        return type instanceof List<?> types ? String.join(" or ", types.stream().map(String::valueOf).toList()) : String.valueOf(type);
    }

    private static boolean same(Object a, Object b) {
        if (a instanceof BigDecimal x && b instanceof BigDecimal y) {
            return x.compareTo(y) == 0;
        }
        return a.equals(b);
    }
}
