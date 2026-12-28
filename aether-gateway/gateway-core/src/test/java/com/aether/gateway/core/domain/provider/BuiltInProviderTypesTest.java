package com.aether.gateway.core.domain.provider;

import com.aether.gateway.core.domain.provider.ProviderTypeSettings.BaseUrl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class BuiltInProviderTypesTest {

    @Test
    void everyBuiltInTypeDeclaresItsSettingsExactlyOnce() {
        assertThat(BuiltInProviderTypes.settings().stream().map(ProviderTypeSettings::type))
                .containsExactlyElementsOf(BuiltInProviderTypes.sorted());
    }

    @ParameterizedTest
    @CsvSource({
            "openai,     https://api.openai.com/v1",
            "anthropic,  https://api.anthropic.com/v1",
            "gemini,     https://generativelanguage.googleapis.com",
            "openrouter, https://openrouter.ai/api/v1",
            "mistral,    https://api.mistral.ai/v1",
            "deepseek,   https://api.deepseek.com",
            "xai,        https://api.x.ai/v1",
            "together,   https://api.together.ai/v1",
            "groq,       https://api.groq.com/openai/v1",
            "cohere,     https://api.cohere.ai/compatibility/v1"})
    void aHostedTypeWithOneOfficialEndpointDefaultsItsBaseUrl(String type, String endpoint) {
        ProviderTypeSettings settings = BuiltInProviderTypes.settingsOf(type).orElseThrow();

        assertThat(settings.baseUrl()).isEqualTo(BaseUrl.DEFAULT);
        assertThat(settings.defaultBaseUrl()).contains(endpoint);
        assertThat(settings.firstMissing(Map.of())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mock", "ollama", "openai-compatible"})
    void aTypeWithNoWellKnownEndpointRequiresABaseUrl(String type) {
        ProviderTypeSettings settings = BuiltInProviderTypes.settingsOf(type).orElseThrow();

        assertThat(settings.baseUrl()).isEqualTo(BaseUrl.REQUIRED);
        assertThat(settings.defaultBaseUrl()).isEmpty();
        assertThat(settings.firstMissing(Map.of())).hasValueSatisfying(missing -> {
            assertThat(missing.names()).isEqualTo("'baseUrl'");
            assertThat(missing.meaning()).isNotBlank();
        });
        assertThat(settings.firstMissing(Map.of("baseUrl", "https://models.example.com"))).isEmpty();
    }

    @Test
    void aBlankValueDoesNotSatisfyARequiredSetting() {
        ProviderTypeSettings settings = BuiltInProviderTypes.settingsOf("openai-compatible").orElseThrow();

        assertThat(settings.firstMissing(Map.of("baseUrl", "  "))).isPresent();
    }

    @Test
    void theEchoTypeAnswersInProcessAndHasNoBaseUrl() {
        ProviderTypeSettings settings = BuiltInProviderTypes.settingsOf("echo").orElseThrow();

        assertThat(settings.baseUrl()).isEqualTo(BaseUrl.NOT_APPLICABLE);
        assertThat(settings.required()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "bedrock,          https://bedrock-runtime.{region}.amazonaws.com",
            "bedrock-converse, https://bedrock-runtime.{region}.amazonaws.com",
            "vertex,           https://{region}-aiplatform.googleapis.com",
            "azure-openai,     https://{resource}.openai.azure.com"})
    void aCloudTypeDerivesItsBaseUrlFromItsOtherSettings(String type, String pattern) {
        ProviderTypeSettings settings = BuiltInProviderTypes.settingsOf(type).orElseThrow();

        assertThat(settings.baseUrl()).isEqualTo(BaseUrl.DERIVED);
        assertThat(settings.baseUrlPattern()).isEqualTo(pattern);
        assertThat(settings.defaultBaseUrl()).isEmpty();
    }

    @Test
    void theCloudTypesNameTheSettingsTheirAddressIsDerivedFrom() {
        assertThat(requiredNames("bedrock")).containsExactly("'region'");
        assertThat(requiredNames("bedrock-converse")).containsExactly("'region'");
        assertThat(requiredNames("vertex")).containsExactly("'region'", "'project'");
        assertThat(requiredNames("azure-openai")).containsExactly("'resource' or 'endpoint'");
    }

    @Test
    void aSettingWithAlternativesIsSatisfiedByAnyOneOfThem() {
        ProviderTypeSettings azure = BuiltInProviderTypes.settingsOf("azure-openai").orElseThrow();

        assertThat(azure.firstMissing(Map.of())).isPresent();
        assertThat(azure.firstMissing(Map.of("resource", "contoso"))).isEmpty();
        assertThat(azure.firstMissing(Map.of("endpoint", "https://contoso.example.com"))).isEmpty();
    }

    @Test
    void theFirstUnmetSettingIsReportedInDeclaredOrder() {
        ProviderTypeSettings vertex = BuiltInProviderTypes.settingsOf("vertex").orElseThrow();

        assertThat(vertex.firstMissing(Map.of("project", "p1")).orElseThrow().names()).isEqualTo("'region'");
        assertThat(vertex.firstMissing(Map.of("region", "us-central1")).orElseThrow().names()).isEqualTo("'project'");
    }

    @Test
    void aCustomTypeHasNoDeclaredSettings() {
        assertThat(BuiltInProviderTypes.settingsOf("in-house")).isEmpty();
    }

    private static List<String> requiredNames(String type) {
        return BuiltInProviderTypes.settingsOf(type).orElseThrow().required().stream()
                .map(ProviderTypeSettings.Required::names)
                .toList();
    }

    @Test
    void theTypesWithAConventionalKeyVariableAreTheHostedOnesAndAzure() {
        assertThat(BuiltInProviderTypes.settings().stream().filter(row -> row.defaultApiKeyEnvVar().isPresent()).map(ProviderTypeSettings::type))
                .containsExactly("anthropic", "azure-openai", "cohere", "deepseek", "gemini", "groq", "mistral", "openai",
                        "openrouter", "together", "xai");
    }
}
