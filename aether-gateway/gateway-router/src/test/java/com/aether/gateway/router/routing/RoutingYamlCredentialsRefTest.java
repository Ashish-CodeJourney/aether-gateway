package com.aether.gateway.router.routing;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoutingYamlCredentialsRefTest {

    private final RoutingYamlParser parser = new RoutingYamlParser();

    private static String provider(String type, String extra) {
        return """
                providers:
                  p:
                    type: %s
                    baseUrl: https://upstream.example.com
                %s
                routes: []
                """.formatted(type, extra);
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", "openai-compatible", "anthropic", "gemini", "ollama", "groq", "mistral",
            "openrouter", "deepseek", "xai", "together", "cohere"})
    void anApiKeyProviderCanReferenceAStoredCredentialInsteadOfAnEnvVar(String type) {
        var config = parser.parse(provider(type, "    credentialsRef: team-a-key")).providers().get("p");

        assertThat(config.credentialsRef()).isEqualTo("team-a-key");
        assertThat(config.apiKeyEnvVar()).isNull();
    }

    @Test
    void withoutAReferenceTheEnvVarStillApplies() {
        var config = parser.parse("providers:\n  p:\n    type: groq\nroutes: []\n").providers().get("p");

        assertThat(config.credentialsRef()).isNull();
        assertThat(config.apiKeyEnvVar()).isEqualTo("GROQ_API_KEY");
    }

    @Test
    void anEnvVarAndAReferenceTogetherAreRefused() {
        String yaml = provider("openai", "    credentialsRef: team-a-key\n    apiKeyEnvVar: OPENAI_API_KEY");

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'p'")
                .hasMessageContaining("either apiKeyEnvVar or credentialsRef");
    }

    @ParameterizedTest
    @ValueSource(strings = {"bedrock", "bedrock-converse", "vertex", "mock", "echo"})
    void aProviderWithoutAnApiKeyCannotReferenceAStoredCredential(String type) {
        String yaml = provider(type, "    credentialsRef: team-a-key");

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'p'")
                .hasMessageContaining("credentialsRef");
    }

    @Test
    void onlyProvidersThatAuthenticateWithOneApiKeyCanTakeABroughtKey() {
        org.assertj.core.api.Assertions.assertThat(java.util.List.of("openai", "anthropic", "gemini", "ollama", "groq"))
                .allMatch(RoutingYamlParser::authenticatesWithApiKey);
        org.assertj.core.api.Assertions.assertThat(java.util.List.of("bedrock", "bedrock-converse", "vertex", "echo", "mock"))
                .noneMatch(RoutingYamlParser::authenticatesWithApiKey);
    }
}
