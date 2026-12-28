package com.aether.gateway.router.routing;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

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

    private static ProviderConfig provider(String settings) {
        String yaml = "providers:\n  p:\n" + settings.indent(4) + "routes: []\n";
        return new RoutingYamlParser().parse(yaml).providers().get("p");
    }
}
