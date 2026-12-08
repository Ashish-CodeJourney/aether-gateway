package com.aether.gateway.core.domain.eval;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Issue #30: a deterministic property an evaluation case's output must have. */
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
            default -> throw new IllegalArgumentException(
                    "unknown expectation type '" + type + "'; supported: exact, contains, regex");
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
}
