package com.aether.gateway.router.routing;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoutingYamlAzureOpenAiTest {

    private final RoutingYamlParser parser = new RoutingYamlParser();

    private ProviderConfig parse(String settings) {
        return parser.parse("""
                providers:
                  azure:
                    type: azure-openai
                %s
                routes: []
                """.formatted(settings.indent(4))).providers().get("azure");
    }

    @Test
    void aResourceNameBecomesTheResourceEndpointWithApiKeyAuthByDefault() {
        ProviderConfig config = parse("""
                resource: contoso-ai
                apiVersion: "2024-10-21"
                deployments:
                  gpt-4o: prod-gpt-4o
                """);

        assertThat(config.baseUrl()).isEqualTo("https://contoso-ai.openai.azure.com");
        assertThat(config.apiKeyEnvVar()).isEqualTo("AZURE_OPENAI_API_KEY");
        assertThat(config.azure().apiVersion()).isEqualTo("2024-10-21");
        assertThat(config.azure().deployments()).isEqualTo(Map.of("gpt-4o", "prod-gpt-4o"));
        assertThat(config.azure().credentials()).isEqualTo(AzureSettings.API_KEY);
    }

    @Test
    void anEndpointIsUsedAsTheBaseUrlAndNoApiVersionMeansTheV1Endpoint() {
        ProviderConfig config = parse("endpoint: https://contoso.cognitiveservices.azure.com/\n");

        assertThat(config.baseUrl()).isEqualTo("https://contoso.cognitiveservices.azure.com/");
        assertThat(config.azure().apiVersion()).isNull();
        assertThat(config.azure().deployments()).isEmpty();
    }

    @Test
    void aResourceOrEndpointIsRequired() {
        assertThatThrownBy(() -> parse("apiVersion: \"2024-10-21\"\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'azure'")
                .hasMessageContaining("resource");
    }

    @Test
    void aResourceNameMustBeAPlainHostLabel() {
        assertThatThrownBy(() -> parse("resource: evil.example.com/x\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("resource");
    }

    @Test
    void entraClientSecretAuthReadsTenantClientAndSecretFromNamedEnvVars() {
        ProviderConfig config = parse("""
                resource: contoso-ai
                credentials: client-secret
                clientSecretEnvVar: MY_SECRET
                """);

        assertThat(config.apiKeyEnvVar()).isNull();
        assertThat(config.azure().credentials()).isEqualTo(AzureSettings.CLIENT_SECRET);
        assertThat(config.azure().tenantIdEnvVar()).isEqualTo("AZURE_TENANT_ID");
        assertThat(config.azure().clientIdEnvVar()).isEqualTo("AZURE_CLIENT_ID");
        assertThat(config.azure().clientSecretEnvVar()).isEqualTo("MY_SECRET");
    }

    @Test
    void managedIdentityAuthNeedsNoApiKey() {
        ProviderConfig config = parse("resource: contoso-ai\ncredentials: managed-identity\n");

        assertThat(config.apiKeyEnvVar()).isNull();
        assertThat(config.azure().credentials()).isEqualTo(AzureSettings.MANAGED_IDENTITY);
    }

    @Test
    void anUnknownCredentialsModeIsRefused() {
        assertThatThrownBy(() -> parse("resource: contoso-ai\ncredentials: password\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("credentials");
    }

    @Test
    void aStoredCredentialCanSupplyTheApiKey() {
        ProviderConfig config = parse("resource: contoso-ai\ncredentialsRef: team-azure\n");

        assertThat(config.credentialsRef()).isEqualTo("team-azure");
        assertThat(config.apiKeyEnvVar()).isNull();
    }

    @Test
    void aStoredCredentialCannotBeCombinedWithEntraAuth() {
        assertThatThrownBy(() -> parse("resource: contoso-ai\ncredentials: managed-identity\ncredentialsRef: team-azure\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("credentialsRef");
    }

    @Test
    void otherProviderTypesHaveNoAzureSettings() {
        ProviderConfig config = parser.parse("""
                providers:
                  openai:
                    type: openai
                    baseUrl: https://api.openai.com/v1
                routes: []
                """).providers().get("openai");

        assertThat(config.azure()).isEqualTo(AzureSettings.NONE);
    }
}
