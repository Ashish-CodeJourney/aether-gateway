package com.aether.gateway.proxy.config;

import com.aether.gateway.proxy.AetherGatewayApplication;
import com.aether.gateway.router.routing.RoutingConfigurationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.builder.SpringApplicationBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #196: the gateway does not start on a routing file that leaves
 * out a setting a provider's type requires, and says which provider,
 * which type and which setting. It used to be a NullPointerException,
 * or for {@code mock} an error on the first request.
 */
class RequiredProviderSettingsTest {

    @ParameterizedTest
    @CsvSource({
            "mock,              baseUrl",
            "ollama,            baseUrl",
            "openai-compatible, baseUrl",
            "bedrock,           region",
            "bedrock-converse,  region",
            "vertex,            region"})
    void theGatewayDoesNotStartOnAProviderMissingARequiredSetting(String type, String setting, @TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), """
                providers:
                  primary:
                    type: %s
                routes:
                  - alias: chat
                    chain:
                      - { provider: primary, model: m1 }
                """.formatted(type));

        assertThatThrownBy(() -> start(routing, tempDir))
                .rootCause()
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Provider 'primary' of type '" + type + "' requires '" + setting + "'");
    }

    @Test
    void aProviderWithNoTypeAndNoBaseUrlFailsAtStartupNotOnTheFirstRequest(@TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), """
                providers:
                  primary:
                    apiKeyEnvVar: SOME_KEY
                routes:
                  - alias: chat
                    chain:
                      - { provider: primary, model: m1 }
                """);

        assertThatThrownBy(() -> start(routing, tempDir))
                .rootCause()
                .hasMessageContaining("Provider 'primary' of type 'mock' (the default when 'type' is not set) requires 'baseUrl'")
                .hasMessageContaining("type: echo");
    }

    @Test
    void anAzureProviderWithNeitherResourceNorEndpointFailsAtStartup(@TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), """
                providers:
                  azure:
                    type: azure-openai
                routes: []
                """);

        assertThatThrownBy(() -> start(routing, tempDir))
                .rootCause()
                .hasMessageContaining("Provider 'azure' of type 'azure-openai' requires 'resource' or 'endpoint'");
    }

    @Test
    void aChainNamingAnUndeclaredProviderFailsAtStartup(@TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), """
                providers:
                  primary:
                    type: echo
                routes:
                  - alias: chat
                    chain:
                      - { provider: primry, model: m1 }
                """);

        assertThatThrownBy(() -> start(routing, tempDir))
                .rootCause()
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Route 'chat' chain member 1 names provider 'primry'");
    }

    private static void start(Path routing, Path tempDir) {
        new SpringApplicationBuilder(AetherGatewayApplication.class)
                .profiles("lite")
                .run("--server.port=0",
                        "--aether.routing.config-path=" + routing,
                        "--aether.cost-model.config-path=../cost-model.yaml",
                        "--aether.lite.data-dir=" + tempDir.resolve("data"))
                .close();
    }
}
