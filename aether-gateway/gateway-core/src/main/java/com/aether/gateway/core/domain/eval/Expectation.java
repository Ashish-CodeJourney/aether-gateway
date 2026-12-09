package com.aether.gateway.core.domain.eval;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Issue #30: a property an evaluation case's output must have; every kind but {@link Judge} is checked locally. */
public sealed interface Expectation {

    String type();

    String value();

    /** Empty when the output satisfies the expectation, otherwise why it does not. */
    Optional<String> mismatch(String output);

    static Expectation of(String type, String value) {
        if (value == null) {
            throw new IllegalArgumentException("an expectation needs a value");
        }
        return switch (type == null ? "" : type) {
            case "exact" -> new Exact(value);
            case "contains" -> new Contains(value);
            case "regex" -> new Regex(value);
            case "json_schema" -> new JsonSchema(value);
            case "judge" -> new Judge(value);
            default -> throw new IllegalArgumentException(
                    "unknown expectation type '" + type + "'; supported: exact, contains, regex, json_schema, judge");
        };
    }

    record Exact(String value) implements Expectation {
        @Override
        public String type() {
            return "exact";
        }

        @Override
        public Optional<String> mismatch(String output) {
            return Objects.equals(value, output) ? Optional.empty() : Optional.of("expected exactly \"" + value + "\"");
        }
    }

    record Contains(String value) implements Expectation {
        @Override
        public String type() {
            return "contains";
        }

        @Override
        public Optional<String> mismatch(String output) {
            return output != null && output.contains(value)
                    ? Optional.empty()
                    : Optional.of("expected the output to contain \"" + value + "\"");
        }
    }

    final class Regex implements Expectation {
        private final String value;
        private final Pattern pattern;

        public Regex(String value) {
            this.value = value;
            this.pattern = compile(value);
        }

        private static Pattern compile(String value) {
            try {
                return Pattern.compile(value);
            } catch (PatternSyntaxException e) {
                throw new IllegalArgumentException("invalid regex '" + value + "': " + e.getDescription());
            }
        }

        @Override
        public String type() {
            return "regex";
        }

        @Override
        public String value() {
            return value;
        }

        @Override
        public Optional<String> mismatch(String output) {
            return output != null && pattern.matcher(output).find()
                    ? Optional.empty()
                    : Optional.of("expected the output to match /" + value + "/");
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Regex regex && regex.value.equals(value);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }

        @Override
        public String toString() {
            return "Regex[" + value + "]";
        }
    }

    /** The output must be JSON (optionally inside a Markdown code fence) that satisfies the schema. */
    final class JsonSchema implements Expectation {
        private final String value;
        private final Map<?, ?> schema;

        public JsonSchema(String value) {
            this.value = value;
            this.schema = parseSchema(value);
        }

        private static Map<?, ?> parseSchema(String value) {
            try {
                if (MiniJson.parse(value) instanceof Map<?, ?> map) {
                    return map;
                }
                throw new IllegalArgumentException("invalid JSON schema: it must be a JSON object");
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(e.getMessage().startsWith("invalid JSON schema")
                        ? e.getMessage() : "invalid JSON schema: " + e.getMessage());
            }
        }

        @Override
        public String type() {
            return "json_schema";
        }

        @Override
        public String value() {
            return value;
        }

        @Override
        public Optional<String> mismatch(String output) {
            if (output == null) {
                return Optional.of("output is not JSON: there is no output");
            }
            Object parsed;
            try {
                parsed = MiniJson.parse(unfenced(output));
            } catch (IllegalArgumentException e) {
                return Optional.of("output is not JSON: " + e.getMessage());
            }
            return JsonSchemaCheck.violation(schema, parsed, "$");
        }

        private static String unfenced(String output) {
            String trimmed = output.strip();
            if (!trimmed.startsWith("```")) {
                return trimmed;
            }
            int firstLineEnd = trimmed.indexOf('\n');
            int closing = trimmed.lastIndexOf("```");
            return firstLineEnd < 0 || closing <= firstLineEnd ? trimmed : trimmed.substring(firstLineEnd + 1, closing).strip();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof JsonSchema s && s.value.equals(value);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }

        @Override
        public String toString() {
            return "JsonSchema[" + value + "]";
        }
    }

    /** A judge model grades the output against a rubric; scored by the {@code Evaluator} through a {@code JudgePort}. */
    record Judge(String value) implements Expectation {
        public Judge {
            if (value.isBlank()) {
                throw new IllegalArgumentException("a judge expectation needs a rubric");
            }
        }

        @Override
        public String type() {
            return "judge";
        }

        @Override
        public Optional<String> mismatch(String output) {
            return Optional.of("no judge model configured: set aether.evaluation.judge-model or pass judge_model");
        }
    }
}
