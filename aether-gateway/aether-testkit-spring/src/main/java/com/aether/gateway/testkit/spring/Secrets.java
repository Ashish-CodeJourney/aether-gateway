package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.cassette.Redaction;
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
 * variable whose name has a word for a credential in it, such as
 * {@code db.password}, {@code backup.api-key-2} or {@code openai.key},
 * whichever provider or other service it is for. A name that ends in what
 * is said about a credential, such as {@code token-uri}, is not one.
 */
final class Secrets {

    /** Read on a name in lower case whose words are separated by hyphens. A name that is only "pwd" is a shell's working directory. */
    private static final Pattern NAMED_LIKE_ONE = Pattern.compile("(.*-)?(api-?keys?|access-?keys?|private-?keys?|secrets?|token|passwords?|passwd|(?<=-)pwd"
            + "|passphrase|credentials?|authorization)(-.*)?|(.*-)?keys?(-\\d+)*-?");
    private static final Pattern ABOUT_ONE = Pattern.compile(".*-(uri|url|endpoint|host|path|file|location|type|name|alias|header|prefix|format|encoder"
            + "|algorithm|policy|limit|count|length|size|ttl|timeout|expiry|expiration|lifetime|validity|enabled|required)");
    private static final Pattern WORD_BREAK = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|[^A-Za-z0-9]+");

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

    /** Without the values too short to be a secret, which would be masked in ordinary text, and the key this module makes up. */
    static List<String> usable(Stream<String> values) {
        return values.filter(Objects::nonNull).map(String::strip).filter(value -> value.length() >= Redaction.SHORTEST_SECRET && !value.equals(StandInApiKeys.VALUE)).distinct().toList();
    }

    private static boolean namedLikeOne(String name) {
        String words = WORD_BREAK.matcher(name).replaceAll("-").toLowerCase(Locale.ROOT);
        return NAMED_LIKE_ONE.matcher(words).matches() && !ABOUT_ONE.matcher(words).matches();
    }

    private static String valueOf(ConfigurableEnvironment environment, String name) {
        try {
            return environment.getProperty(name);
        } catch (IllegalArgumentException refersToSomethingUnset) {
            return null;
        }
    }
}
