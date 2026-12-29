package com.aether.gateway.testkit.cassette;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * What the surroundings of a test run say about cassettes: the mode a
 * developer asked for on the command line, whether this is a CI run, and
 * where cassettes live. A system property wins over the environment
 * variable of the same meaning.
 *
 * <table>
 *   <caption>Settings</caption>
 *   <tr><th>System property</th><th>Environment variable</th><th>Meaning</th></tr>
 *   <tr><td>{@code aether.testkit.mode}</td><td>{@code AETHER_TESTKIT_MODE}</td>
 *       <td>{@code replay}, {@code record} or {@code record-missing}</td></tr>
 *   <tr><td>{@code aether.testkit.record-in-ci}</td><td>{@code AETHER_TESTKIT_RECORD_IN_CI}</td>
 *       <td>{@code true} to allow recording on a CI service</td></tr>
 *   <tr><td>{@code aether.testkit.cassettes.dir}</td><td>{@code AETHER_TESTKIT_CASSETTES_DIR}</td>
 *       <td>the directory cassettes are kept in</td></tr>
 * </table>
 */
public final class RecordingEnvironment {

    public static final String MODE_PROPERTY = "aether.testkit.mode";
    public static final String MODE_VARIABLE = "AETHER_TESTKIT_MODE";
    public static final String RECORD_IN_CI_PROPERTY = "aether.testkit.record-in-ci";
    public static final String RECORD_IN_CI_VARIABLE = "AETHER_TESTKIT_RECORD_IN_CI";
    public static final String CASSETTES_DIRECTORY_PROPERTY = "aether.testkit.cassettes.dir";
    public static final String CASSETTES_DIRECTORY_VARIABLE = "AETHER_TESTKIT_CASSETTES_DIR";

    private static final List<String> CI_VARIABLES = List.of(
            "CI", "GITHUB_ACTIONS", "GITLAB_CI", "JENKINS_URL", "TF_BUILD", "BUILDKITE", "CIRCLECI", "TEAMCITY_VERSION");

    private record Setting(String source, String value) {
    }

    private final UnaryOperator<String> properties;
    private final UnaryOperator<String> variables;

    private RecordingEnvironment(UnaryOperator<String> properties, UnaryOperator<String> variables) {
        this.properties = properties;
        this.variables = variables;
    }

    /** The JVM's system properties and the process environment. */
    public static RecordingEnvironment system() {
        return new RecordingEnvironment(System::getProperty, System::getenv);
    }

    /** An environment read through these lookups, each returning null for a name that is not set. */
    public static RecordingEnvironment of(UnaryOperator<String> properties, UnaryOperator<String> environmentVariables) {
        return new RecordingEnvironment(Objects.requireNonNull(properties, "properties"), Objects.requireNonNull(environmentVariables, "environmentVariables"));
    }

    /** The mode the environment asks for, or {@code fallback} when it asks for none. */
    public CassetteMode mode(CassetteMode fallback) {
        return setting(MODE_PROPERTY, MODE_VARIABLE)
                .map(asked -> Arrays.stream(CassetteMode.values())
                        .filter(mode -> mode.name().equals(asked.value().trim().toUpperCase(Locale.ROOT).replace('-', '_')))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Unknown cassette mode \"" + asked.value() + "\" in " + asked.source()
                                + ". Use replay, record or record-missing.")))
                .orElse(fallback);
    }

    /** The cassette directory the environment names, if it names one. */
    public Optional<Path> cassetteDirectory() {
        return setting(CASSETTES_DIRECTORY_PROPERTY, CASSETTES_DIRECTORY_VARIABLE).map(named -> Path.of(named.value().trim()));
    }

    /**
     * True when an environment variable a CI service sets has any value
     * but {@code false} or {@code 0}: {@code CI}, {@code GITHUB_ACTIONS},
     * {@code GITLAB_CI}, {@code JENKINS_URL}, {@code TF_BUILD},
     * {@code BUILDKITE}, {@code CIRCLECI} or {@code TEAMCITY_VERSION}.
     */
    public boolean continuousIntegration() {
        return ciVariable().isPresent();
    }

    /** The variable that says this is a CI run. */
    Optional<String> ciVariable() {
        return CI_VARIABLES.stream().filter(variable -> {
            String value = variables.apply(variable);
            return value != null && !value.isBlank() && !value.equalsIgnoreCase("false") && !value.equals("0");
        }).findFirst();
    }

    /** True when recording on CI was asked for explicitly. */
    public boolean recordingForcedInCi() {
        return setting(RECORD_IN_CI_PROPERTY, RECORD_IN_CI_VARIABLE).map(forced -> forced.value().trim().equalsIgnoreCase("true")).orElse(false);
    }

    private Optional<Setting> setting(String property, String variable) {
        return present(property, properties.apply(property)).or(() -> present(variable, variables.apply(variable)));
    }

    private static Optional<Setting> present(String source, String value) {
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(new Setting(source, value));
    }
}
