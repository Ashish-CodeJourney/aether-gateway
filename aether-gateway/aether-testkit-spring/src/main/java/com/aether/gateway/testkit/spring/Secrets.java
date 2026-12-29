package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.cassette.Redaction;
import org.junit.jupiter.api.extension.ExtensionConfigurationException;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The values a recording must not hold: every property and environment
 * variable whose name has a word for a credential in it, such as
 * {@code db.password}, {@code backup.api-key-2} or {@code PGPASSWORD},
 * whichever provider or other service it is for, and the password in the
 * address any other one holds. A name that ends in what is said about a
 * credential, such as {@code token-uri}, is not one.
 */
final class Secrets {

    /** A value and the setting it is from. {@code certain} is one the application calls its providers with. */
    private record Secret(String setting, String value, boolean certain) {
        boolean usable() {
            return value.length() >= Redaction.SHORTEST_SECRET && !value.equals(StandInApiKeys.VALUE);
        }
    }

    /** Anywhere in a name, whose words are then written together. */
    private static final Pattern WORD_FOR_ONE = Pattern.compile("password|passwd|passphrase|secret|apikey|accesskey|privatekey|token(?!iz)|credential|jwt|bearer"
            + "|connectionstring|authorization");
    /** Only as a word of its own, in lower case with hyphens between the words. A name that is only "pwd" is a shell's working directory. */
    private static final Pattern SHORT_WORD_FOR_ONE = Pattern.compile("(.*-)?(pass|pat|auth|(?<=-)pwd|keys|(?!(monkey|donkey|turkey|hockey|jockey|whiskey)\\b)[a-z0-9]*key)(-.*)?");
    private static final Pattern ABOUT_ONE = Pattern.compile("(.*-)?(uri|url|endpoint|host|path|dir|directory|folder|file|location|type|name|username|alias|header|prefix|format|encoder"
            + "|algorithm|policy|limit|count|length|size|ttl|timeout|expiry|expiration|lifetime|validity|enabled|required|serializer|deserializer|class"
            + "|column|generator|provider|store|sock|socket|realm|mode|method|scheme|strategy|issuer|audience|scopes?)"
            + "|(.*-)?(max|min|num|total|prompt|completion|input|output)-(.*-)?tokens?(-.*)?|(.*-)?tokens?-per-.*");
    private static final Pattern WORD_BREAK = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|[^A-Za-z0-9]+");
    private static final Pattern EDGE = Pattern.compile("^-+|-+$");

    /** The part between the user name and the host of {@code scheme://user:password@host}. */
    private static final Pattern IN_AN_ADDRESS = Pattern.compile("[A-Za-z][A-Za-z0-9+.-]*://[^/?#\\s:@]*:([^/?#\\s]+)@");
    private static final Pattern IN_AN_ORACLE_ADDRESS = Pattern.compile("jdbc:oracle:[a-z0-9]+:[^/@\\s]+/([^@\\s]+)@");
    private static final Pattern BETWEEN_PARAMETERS = Pattern.compile("[;&?\\s]+");
    private static final Pattern BETWEEN_PARAMETERS_WITH_COMMAS = Pattern.compile("[;&?,\\s]+");
    private static final String SIGNATURE_OF_AN_ADDRESS = "sig";

    private final List<Secret> secrets;
    private final Function<String, Optional<String>> settings;

    private Secrets(List<Secret> secrets, Function<String, Optional<String>> settings) {
        this.secrets = secrets;
        this.settings = settings;
    }

    static Secrets in(ConfigurableEnvironment environment) {
        return new Secrets(environment.getPropertySources().stream()
                .filter(EnumerablePropertySource.class::isInstance)
                .flatMap(source -> Arrays.stream(((EnumerablePropertySource<?>) source).getPropertyNames()))
                .distinct()
                .flatMap(name -> valueOf(environment, name).stream().flatMap(value -> secretsOf(name, value)))
                .toList(), name -> valueOf(environment, name));
    }

    /** These as well, from variables that are not in the environment Spring knows. */
    Secrets andIn(Map<String, String> variables) {
        Stream<Secret> more = variables.entrySet().stream().flatMap(variable -> secretsOf(variable.getKey(), variable.getValue()));
        return new Secrets(Stream.concat(secrets.stream(), more).toList(),
                name -> settings.apply(name).or(() -> Optional.ofNullable(variables.get(name))));
    }

    /** What the application calls a provider with, whatever its name: no annotation takes it out. */
    Secrets andCredential(String setting, String value) {
        return value == null ? this : new Secrets(Stream.concat(Stream.of(new Secret(setting, value, true)), secrets.stream()).toList(), settings);
    }

    List<String> values() {
        return secrets.stream().filter(Secret::usable).map(Secret::value).distinct().toList();
    }

    Redaction addedTo(Redaction redaction) {
        return secrets.stream().filter(Secret::usable).distinct().reduce(redaction,
                (all, secret) -> all.secretOf(secret.setting(), secret.value()), (first, second) -> second);
    }

    /** With the settings a test takes out by name, and those it names, or gives the values of, put in. */
    Secrets chosenBy(AetherCassette cassette, boolean recording) {
        List<String> notSecret = Arrays.stream(cassette.notSecret()).map(Secrets::sameName).toList();
        Stream<Secret> kept = secrets.stream().filter(secret -> secret.certain() || !notSecret.contains(sameName(secret.setting())));
        Stream<Secret> named = Arrays.stream(cassette.alsoSecret()).map(entry -> settings.apply(entry)
                .map(value -> new Secret(entry, value.strip(), true))
                .orElseGet(() -> new Secret(null, entry.strip(), true)));
        List<Secret> added = named.toList();
        if (recording) {
            added.stream().filter(secret -> secret.value().length() < Redaction.SHORTEST_SECRET).findFirst().ifPresent(secret -> {
                throw new ExtensionConfigurationException("@AetherCassette(alsoSecret = ...) has "
                        + (secret.setting() == null ? "a value" : "the setting \"" + secret.setting() + "\", whose value is one")
                        + " that is too short to mask: it would match ordinary text. A secret needs at least " + Redaction.SHORTEST_SECRET
                        + " characters. Give the test a longer one, or leave the field it is in out with excludeFields.");
            });
        }
        return new Secrets(Stream.concat(kept, added.stream()).toList(), settings);
    }

    private static Stream<Secret> secretsOf(String name, String value) {
        Stream<String> all = namedLikeOne(name) ? Stream.of(value.strip()) : Stream.empty();
        return Stream.concat(all, passwordsIn(value)).map(secret -> new Secret(name, secret, false));
    }

    private static Stream<String> passwordsIn(String value) {
        Stream<String> inAddresses = Stream.of(IN_AN_ADDRESS, IN_AN_ORACLE_ADDRESS)
                .flatMap(address -> address.matcher(value).results().map(found -> found.group(1)));
        Stream<String> inParameters = Stream.of(BETWEEN_PARAMETERS, BETWEEN_PARAMETERS_WITH_COMMAS).flatMap(between -> between.splitAsStream(value))
                .filter(parameter -> parameter.indexOf('=') > 0)
                .filter(parameter -> namesAPassword(parameter.substring(0, parameter.indexOf('='))))
                .map(parameter -> parameter.substring(parameter.indexOf('=') + 1));
        return Stream.concat(inAddresses, inParameters).flatMap(password -> Stream.of(password, decoded(password))).distinct();
    }

    private static boolean namesAPassword(String parameter) {
        return parameter.equalsIgnoreCase(SIGNATURE_OF_AN_ADDRESS) || namedLikeOne(parameter);
    }

    private static String decoded(String password) {
        try {
            return URLDecoder.decode(password.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException notEncoded) {
            return password;
        }
    }

    private static boolean namedLikeOne(String name) {
        String words = EDGE.matcher(WORD_BREAK.matcher(name).replaceAll("-").toLowerCase(Locale.ROOT)).replaceAll("");
        return (WORD_FOR_ONE.matcher(words.replace("-", "")).find() || SHORT_WORD_FOR_ONE.matcher(words).matches()) && !ABOUT_ONE.matcher(words).matches();
    }

    /** {@code cache.key} and {@code CACHE_KEY} are one setting to Spring. */
    private static String sameName(String setting) {
        return setting == null ? "" : setting.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    }

    private static Optional<String> valueOf(ConfigurableEnvironment environment, String name) {
        try {
            return Optional.ofNullable(environment.getProperty(name));
        } catch (IllegalArgumentException refersToSomethingUnset) {
            return Optional.empty();
        }
    }
}
