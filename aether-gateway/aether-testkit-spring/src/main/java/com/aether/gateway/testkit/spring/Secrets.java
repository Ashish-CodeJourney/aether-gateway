package com.aether.gateway.testkit.spring;

import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The values a recording must not hold: every property and environment
 * variable that is named like a credential, whichever provider or other
 * service it is for.
 */
final class Secrets {

    private static final Pattern NAMED_LIKE_ONE = Pattern.compile(
            ".*(api-?key|access-?key(-?id)?|private-?key|secret(-?key)?|token|password|passwd|credentials?|authorization)");
    private static final int SHORTEST = 8;

    private Secrets() {
    }

    static List<String> in(ConfigurableEnvironment environment) {
        return usable(environment.getPropertySources().stream()
                .filter(EnumerablePropertySource.class::isInstance)
                .flatMap(source -> Arrays.stream(((EnumerablePropertySource<?>) source).getPropertyNames()))
                .distinct()
                .filter(Secrets::namedLikeOne)
                .map(name -> valueOf(environment, name)));
    }

    static List<String> in(Map<String, String> variables) {
        return usable(variables.entrySet().stream().filter(variable -> namedLikeOne(variable.getKey())).map(Map.Entry::getValue));
    }

    /** Without the values too short to be a secret, which would be masked in ordinary text. */
    static List<String> usable(Stream<String> values) {
        return values.filter(Objects::nonNull).map(String::strip).filter(value -> value.length() >= SHORTEST).distinct().toList();
    }

    private static boolean namedLikeOne(String name) {
        return NAMED_LIKE_ONE.matcher(name.toLowerCase(Locale.ROOT).replace('_', '-')).matches();
    }

    private static String valueOf(ConfigurableEnvironment environment, String name) {
        try {
            return environment.getProperty(name);
        } catch (IllegalArgumentException refersToSomethingUnset) {
            return null;
        }
    }
}
