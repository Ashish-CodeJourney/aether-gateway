package com.aether.gateway.proxy.config;

import com.aether.gateway.proxy.AetherGatewayApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #170: a provider type that neither a factory bean nor the
 * gateway itself recognises is a configuration error, so the gateway
 * does not start on it - it used to build such a provider as the mock
 * adapter and fail on the first request instead.
 */
class UnknownProviderTypeTest {

    @Test
    void theGatewayRefusesToStartOnAMistypedProviderTypeAndNamesTheTypesThatExist(@TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), """
                providers:
                  claude:
                    type: antropic
                    baseUrl: https://8.8.8.8
                routes: []
                """);

        assertThatThrownBy(() -> new SpringApplicationBuilder(AetherGatewayApplication.class)
                .profiles("lite")
                .run("--server.port=0",
                        "--aether.routing.config-path=" + routing,
                        "--aether.cost-model.config-path=../cost-model.yaml",
                        "--aether.lite.data-dir=" + tempDir.resolve("data")))
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Provider 'claude' has unknown type 'antropic'")
                .hasMessageContaining("anthropic, azure-openai, bedrock")
                .hasMessageContaining("ProviderAdapterFactory");
    }
}
