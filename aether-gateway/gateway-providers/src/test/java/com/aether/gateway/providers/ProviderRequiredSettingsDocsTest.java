package com.aether.gateway.providers;

import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderTypeSettings;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #196: the "Required settings per provider type" table in the
 * providers guide is exactly what {@link BuiltInProviderTypes#settings()}
 * says, row for row, so the page cannot promise a default the loader
 * does not apply or leave out a setting it insists on. It lives next
 * to {@link ProviderSupportMatrixTest} because this module's test task
 * already re-runs when the guide changes.
 */
class ProviderRequiredSettingsDocsTest {

    private static final Path PROVIDERS_GUIDE = Path.of("..", "..", "docs", "guides", "providers.md");
    private static final String MARKER = "<!-- provider-required-settings -->";
    private static final String HEADER = "| Provider type | `baseUrl` | Base URL when `baseUrl` is omitted | Also required | Default key variable |";

    @Test
    void theProvidersGuidePrintsTheSettingsTableTheLoaderValidatesAgainst() throws IOException {
        List<String> documented = Files.readAllLines(PROVIDERS_GUIDE).stream()
                .dropWhile(line -> !line.equals(MARKER))
                .skip(1)
                .takeWhile(line -> line.startsWith("|"))
                .toList();

        assertThat(documented).as("the table after %s in %s", MARKER, PROVIDERS_GUIDE).isNotEmpty();
        assertThat(documented.get(0)).isEqualTo(HEADER);
        assertThat(documented.subList(2, documented.size()))
                .containsExactlyElementsOf(BuiltInProviderTypes.settings().stream().map(ProviderRequiredSettingsDocsTest::row).toList());
    }

    private static String row(ProviderTypeSettings type) {
        return "| `" + type.type() + "` | " + baseUrlRule(type) + " | " + baseUrlWhenOmitted(type) + " | " + alsoRequired(type) + " | " + defaultKeyVariable(type) + " |";
    }

    private static String baseUrlRule(ProviderTypeSettings type) {
        return switch (type.baseUrl()) {
            case REQUIRED -> "required";
            case DEFAULT, DERIVED -> "optional";
            case NOT_APPLICABLE -> "not used";
        };
    }

    private static String baseUrlWhenOmitted(ProviderTypeSettings type) {
        return switch (type.baseUrl()) {
            case REQUIRED -> "none: the provider is refused";
            case DEFAULT, DERIVED -> "`" + type.baseUrlPattern() + "`";
            case NOT_APPLICABLE -> "none: answers in-process";
        };
    }

    private static String alsoRequired(ProviderTypeSettings type) {
        String settings = type.required().stream()
                .filter(required -> !required.anyOf().contains("baseUrl"))
                .map(required -> required.anyOf().stream().map(key -> "`" + key + "`").collect(Collectors.joining(" or ")))
                .collect(Collectors.joining(", "));
        return settings.isEmpty() ? "nothing" : settings;
    }

    private static String defaultKeyVariable(ProviderTypeSettings type) {
        return type.defaultApiKeyEnvVar().map(variable -> "`" + variable + "`").orElse("none");
    }

    /** Prints the table, for pasting into the guide after a row changes. */
    public static void main(String[] args) {
        System.out.println(HEADER);
        System.out.println("|---|---|---|---|---|");
        BuiltInProviderTypes.settings().forEach(type -> System.out.println(row(type)));
    }
}
