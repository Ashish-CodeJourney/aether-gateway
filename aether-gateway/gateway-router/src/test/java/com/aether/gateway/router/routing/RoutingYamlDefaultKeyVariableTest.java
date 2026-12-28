package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A hosted provider type reads its conventional key variable only when it
 * calls its default base URL: a key that happens to be in the environment
 * is never assumed for an address the operator typed.
 */
class RoutingYamlDefaultKeyVariableTest {

    private static final String DEFAULTS = """
            openai,     OPENAI_API_KEY
            anthropic,  ANTHROPIC_API_KEY
            gemini,     GEMINI_API_KEY
            openrouter, OPENROUTER_API_KEY
            mistral,    MISTRAL_API_KEY
            deepseek,   DEEPSEEK_API_KEY
            xai,        XAI_API_KEY
            together,   TOGETHER_API_KEY
            groq,       GROQ_API_KEY
            cohere,     COHERE_API_KEY
            """;

    @ParameterizedTest
    @CsvSource(textBlock = DEFAULTS)
    void aProviderAtItsDefaultBaseUrlReadsItsConventionalVariable(String type, String variable) {
        assertThat(provider("type: " + type).apiKeyEnvVar()).isEqualTo(variable);
    }

    @ParameterizedTest
    @CsvSource(textBlock = DEFAULTS)
    void aProviderWithAnExplicitBaseUrlAssumesNoKeyVariable(String type, String variable) {
        assertThat(provider("type: " + type + "\nbaseUrl: https://models.example.com/v1").apiKeyEnvVar()).isNull();
    }

    @ParameterizedTest
    @CsvSource(textBlock = DEFAULTS)
    void aVariableTheOperatorNamesIsUsedAtAnyBaseUrl(String type, String variable) {
        assertThat(provider("type: " + type + "\nbaseUrl: https://models.example.com/v1\napiKeyEnvVar: " + variable).apiKeyEnvVar())
                .isEqualTo(variable);
    }

    @ParameterizedTest
    @CsvSource(textBlock = DEFAULTS)
    void aBlankBaseUrlIsNotAnExplicitOne(String type, String variable) {
        assertThat(provider("type: " + type + "\nbaseUrl: \"\"").apiKeyEnvVar()).isEqualTo(variable);
    }

    static Stream<Arguments> theDefaultAddressSpeltOtherWays() {
        return spellingsPerType((host, path) -> List.of(
                "https://" + host + path,
                "https://" + host + path + "/",
                "https://" + host.toUpperCase(Locale.ROOT) + path,
                "HTTPS://" + host + path,
                "https://" + host + ":443" + path));
    }

    static Stream<Arguments> addressesThatOnlyResembleTheDefault() {
        return spellingsPerType((host, path) -> List.of(
                "http://" + host + path,
                "http://" + host + ":443" + path,
                "https://" + host + ":8443" + path,
                "https://" + host + ".evil.example" + path,
                "https://evil" + host + path,
                "https://eu." + host + path,
                "https://" + host + "@evil.example" + path,
                "https://user@" + host + path,
                "https://evil.example/" + host + path,
                "https://" + host + path + "/other",
                "https://" + host + path + "?to=evil.example",
                "https://" + host + path + "#fragment",
                "https://" + host + "." + path,
                host + path,
                "https://" + host + path + " x"));
    }

    @ParameterizedTest
    @MethodSource("theDefaultAddressSpeltOtherWays")
    void aBaseUrlThatIsTheTypesDefaultAddressKeepsTheDefaultVariable(String type, String baseUrl, String variable) {
        assertThat(provider("type: " + type + "\nbaseUrl: \"" + baseUrl + "\"").apiKeyEnvVar()).isEqualTo(variable);
    }

    @ParameterizedTest
    @MethodSource("addressesThatOnlyResembleTheDefault")
    void anAddressThatOnlyResemblesTheDefaultGetsNoDefaultVariable(String type, String baseUrl, String variable) {
        assertThat(provider("type: " + type + "\nbaseUrl: \"" + baseUrl + "\"").apiKeyEnvVar()).isNull();
    }

    @ParameterizedTest
    @CsvSource({
            "deepseek, https://api.deep\u017feek.com",
            "openai,   https://api.openai.com/V1",
            "openai,   https://api.openai.com/v1%2F",
            "openai,   https://api.openai.com"})
    void aDifferentPathOrALookAlikeLetterIsNotTheDefaultAddress(String type, String baseUrl) {
        assertThat(provider("type: " + type + "\nbaseUrl: \"" + baseUrl + "\"").apiKeyEnvVar()).isNull();
    }

    private static Stream<Arguments> spellingsPerType(BiFunction<String, String, List<String>> spellings) {
        return BuiltInProviderTypes.settings().stream()
                .filter(row -> row.defaultBaseUrl().isPresent())
                .flatMap(row -> {
                    URI address = URI.create(row.defaultBaseUrl().orElseThrow());
                    return spellings.apply(address.getHost(), address.getPath()).stream()
                            .map(baseUrl -> Arguments.of(row.type(), baseUrl, row.defaultApiKeyEnvVar().orElseThrow()));
                });
    }

    private static ProviderConfig provider(String settings) {
        String yaml = "providers:\n  p:\n" + settings.indent(4) + "routes: []\n";
        return new RoutingYamlParser().parse(yaml).providers().get("p");
    }
}
