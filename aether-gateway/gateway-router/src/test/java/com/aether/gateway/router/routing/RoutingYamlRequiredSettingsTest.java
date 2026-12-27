package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderTypeSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #196: a provider that lacks a setting its type requires is
 * refused when routing.yaml is parsed, by a message naming the provider,
 * its type and the setting - never by a NullPointerException, and never
 * by an error on the first request.
 */
class RoutingYamlRequiredSettingsTest {

    private final RoutingYamlParser parser = new RoutingYamlParser();

    private static String providerYaml(String type, Map<String, String> settings) {
        String body = settings.entrySet().stream()
                .map(setting -> "    " + setting.getKey() + ": " + setting.getValue() + "\n")
                .collect(Collectors.joining());
        return "providers:\n  p:\n    type: " + type + "\n" + body + "routes: []\n";
    }

    private static Map<String, String> everyRequiredSettingOf(ProviderTypeSettings type) {
        Map<String, String> settings = new LinkedHashMap<>();
        type.required().forEach(required -> {
            String key = required.anyOf().get(0);
            settings.put(key, "baseUrl".equals(key) ? "https://8.8.8.8" : "example-1");
        });
        return settings;
    }

    static Stream<Arguments> everyRequiredSettingOfEveryBuiltInType() {
        return BuiltInProviderTypes.settings().stream()
                .flatMap(type -> type.required().stream().map(required -> Arguments.of(type.type(), required)));
    }

    @ParameterizedTest
    @MethodSource("everyRequiredSettingOfEveryBuiltInType")
    void aProviderMissingASettingItsTypeRequiresIsRefusedByNameTypeAndSetting(String type, ProviderTypeSettings.Required required) {
        Map<String, String> settings = everyRequiredSettingOf(BuiltInProviderTypes.settingsOf(type).orElseThrow());
        required.anyOf().forEach(settings::remove);

        assertThatThrownBy(() -> parser.parse(providerYaml(type, settings)))
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Provider 'p' of type '" + type + "' requires " + required.names())
                .hasMessageContaining(required.meaning());
    }

    @ParameterizedTest
    @MethodSource("everyRequiredSettingOfEveryBuiltInType")
    void aBlankValueIsRefusedLikeAMissingOne(String type, ProviderTypeSettings.Required required) {
        Map<String, String> settings = everyRequiredSettingOf(BuiltInProviderTypes.settingsOf(type).orElseThrow());
        required.anyOf().forEach(key -> settings.put(key, "\"  \""));

        assertThatThrownBy(() -> parser.parse(providerYaml(type, settings)))
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("requires " + required.names());
    }

    static Stream<String> everyBuiltInType() {
        return BuiltInProviderTypes.sorted().stream();
    }

    @ParameterizedTest
    @MethodSource("everyBuiltInType")
    void aProviderWithExactlyTheSettingsItsTypeRequiresLoads(String type) {
        Map<String, String> settings = everyRequiredSettingOf(BuiltInProviderTypes.settingsOf(type).orElseThrow());

        assertThatCode(() -> parser.parse(providerYaml(type, settings))).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource({
            "openai,     https://api.openai.com/v1",
            "anthropic,  https://api.anthropic.com/v1",
            "gemini,     https://generativelanguage.googleapis.com",
            "groq,       https://api.groq.com/openai/v1"})
    void aHostedProviderWithNoBaseUrlCallsItsVendorsEndpoint(String type, String endpoint) {
        ProviderConfig provider = parser.parse(providerYaml(type, Map.of())).providers().get("p");

        assertThat(provider.baseUrl()).isEqualTo(endpoint);
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", "anthropic", "gemini", "groq"})
    void anExplicitBaseUrlWinsOverTheVendorsEndpoint(String type) {
        ProviderConfig provider = parser.parse(providerYaml(type, Map.of("baseUrl", "https://proxy.example.com/v1"))).providers().get("p");

        assertThat(provider.baseUrl()).isEqualTo("https://proxy.example.com/v1");
    }

    @Test
    void aBlankBaseUrlOnAHostedProviderFallsBackToTheVendorsEndpoint() {
        ProviderConfig provider = parser.parse(providerYaml("anthropic", Map.of("baseUrl", "\"\""))).providers().get("p");

        assertThat(provider.baseUrl()).isEqualTo("https://api.anthropic.com/v1");
    }

    @Test
    void aProviderWithNoTypeIsAMockProviderAndSaysSoWhenItsBaseUrlIsMissing() {
        String untyped = """
                providers:
                  p:
                    apiKeyEnvVar: SOME_KEY
                routes: []
                """;

        assertThatThrownBy(() -> parser.parse(untyped))
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Provider 'p' of type 'mock' (the default when 'type' is not set) requires 'baseUrl'")
                .hasMessageContaining("type: echo");
    }

    @Test
    void aProviderWithNoSettingsAtAllIsRefusedTheSameWay() {
        String empty = """
                providers:
                  p:
                routes: []
                """;

        assertThatThrownBy(() -> parser.parse(empty))
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Provider 'p' of type 'mock'")
                .hasMessageContaining("requires 'baseUrl'");
    }

    @Test
    void anEchoProviderNeedsNothingButItsType() {
        ProviderConfig provider = parser.parse(providerYaml("echo", Map.of())).providers().get("p");

        assertThat(provider.baseUrl()).isNull();
    }

    @Test
    void aCustomTypeDecidesForItselfWhatItNeeds() {
        ProviderConfig provider = parser.parse(providerYaml("in-house", Map.of())).providers().get("p");

        assertThat(provider.baseUrl()).isNull();
    }

    @Test
    void anAzureProviderStillAcceptsABaseUrlInPlaceOfItsEndpoint() {
        ProviderConfig provider = parser.parse(providerYaml("azure-openai", Map.of("baseUrl", "https://contoso.openai.azure.com")))
                .providers().get("p");

        assertThat(provider.baseUrl()).isEqualTo("https://contoso.openai.azure.com");
    }

    @Test
    void aRouteWithoutAnAliasIsRefused() {
        String noAlias = """
                providers:
                  p:
                    type: echo
                routes:
                  - chain:
                      - { provider: p, model: m }
                """;

        assertThatThrownBy(() -> parser.parse(noAlias))
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Route 1 in routing.yaml requires 'alias'");
    }

    @Test
    void aChainMemberWithoutAProviderIsRefused() {
        String noProvider = """
                providers:
                  p:
                    type: echo
                routes:
                  - alias: chat
                    chain:
                      - { provider: p, model: m }
                      - { model: m }
                """;

        assertThatThrownBy(() -> parser.parse(noProvider))
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Route 'chat' chain member 2 requires 'provider'");
    }

    @Test
    void aChainMemberWithoutAModelIsRefused() {
        String noModel = """
                providers:
                  p:
                    type: echo
                routes:
                  - alias: chat
                    chain:
                      - { provider: p }
                """;

        assertThatThrownBy(() -> parser.parse(noModel))
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Route 'chat' chain member 1 (provider 'p') requires 'model'");
    }

    @Test
    void everyOtherRefusalOfARoutingFileIsARoutingConfigurationErrorToo() {
        String unknownStrategy = """
                routes:
                  - alias: chat
                    strategy: round-robin
                """;

        assertThatThrownBy(() -> parser.parse(unknownStrategy))
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("unknown strategy 'round-robin'");
    }
}
