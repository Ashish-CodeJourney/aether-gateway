package com.aether.gateway.starter;

import com.aether.gateway.router.routing.RoutingConfigurationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #196: an application whose routing.yaml leaves out a setting a
 * provider's type requires does not start, and the failure says which
 * provider, which type and which setting. It used to be a
 * NullPointerException, or for {@code mock} an error on the first call.
 */
class RequiredProviderSettingsTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class));

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @CsvSource({
            "mock,              baseUrl",
            "ollama,            baseUrl",
            "openai-compatible, baseUrl",
            "bedrock,           region",
            "bedrock-converse,  region",
            "vertex,            region"})
    void theApplicationDoesNotStartOnAProviderMissingARequiredSetting(String type, String setting) throws IOException {
        Path routing = routing("""
                providers:
                  primary:
                    type: %s
                routes:
                  - alias: chat
                    chain:
                      - { provider: primary, model: m1 }
                """.formatted(type));

        runner.withPropertyValues("aether.routing.location=file:" + routing).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .rootCause()
                    .isInstanceOf(RoutingConfigurationException.class)
                    .hasMessageContaining("Provider 'primary' of type '" + type + "' requires '" + setting + "'");
        });
    }

    @Test
    void aProviderWithNoTypeAndNoBaseUrlFailsAtStartupNotOnTheFirstCall() throws IOException {
        Path routing = routing("""
                providers:
                  primary:
                    apiKeyEnvVar: SOME_KEY
                routes:
                  - alias: chat
                    chain:
                      - { provider: primary, model: m1 }
                """);

        runner.withPropertyValues("aether.routing.location=file:" + routing).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .rootCause()
                    .hasMessageContaining("Provider 'primary' of type 'mock' (the default when 'type' is not set) requires 'baseUrl'")
                    .hasMessageContaining("type: echo");
        });
    }

    @Test
    void anAzureProviderWithNeitherResourceNorEndpointFailsAtStartup() throws IOException {
        Path routing = routing("""
                providers:
                  azure:
                    type: azure-openai
                routes: []
                """);

        runner.withPropertyValues("aether.routing.location=file:" + routing).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .rootCause()
                    .hasMessageContaining("Provider 'azure' of type 'azure-openai' requires 'resource' or 'endpoint'");
        });
    }

    @Test
    void aChainNamingAnUndeclaredProviderFailsAtStartup() throws IOException {
        Path routing = routing("""
                providers:
                  primary:
                    type: echo
                routes:
                  - alias: chat
                    chain:
                      - { provider: primry, model: m1 }
                """);

        runner.withPropertyValues("aether.routing.location=file:" + routing).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .rootCause()
                    .isInstanceOf(RoutingConfigurationException.class)
                    .hasMessageContaining("Route 'chat' chain member 1 names provider 'primry'");
        });
    }

    private Path routing(String yaml) throws IOException {
        return Files.writeString(tempDir.resolve("routing.yaml"), yaml);
    }
}
