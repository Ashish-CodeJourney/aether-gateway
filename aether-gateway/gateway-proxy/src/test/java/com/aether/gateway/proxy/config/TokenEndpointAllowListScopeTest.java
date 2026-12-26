package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.proxy.AetherGatewayApplication;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.SsrfProtectionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issues #166 and #170: the operator's allow-list of provider hosts
 * lets a provider's base URL sit on a private address, and nothing
 * else. A token endpoint on that same allow-listed host is still
 * refused, so the allow-list cannot be used to make the gateway fetch
 * credentials from an internal address.
 */
class TokenEndpointAllowListScopeTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class TokenEndpointOnTheAllowListedHost {

        @Bean
        ProviderAdapterContext entraAuthorityOnLoopback() {
            return ProviderAdapterResolver.systemContext().withEnvironment(Map.of(
                    "AZURE_TENANT_ID", "tenant", "AZURE_CLIENT_ID", "client", "AZURE_CLIENT_SECRET", "secret",
                    "AZURE_AUTHORITY_HOST", "https://127.0.0.1", "AETHER_AZURE_TOKEN_HOSTS", "127.0.0.1"));
        }
    }

    @Test
    void anAllowListedProviderHostIsStillRefusedAsATokenEndpoint(@TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), """
                providers:
                  azure:
                    type: azure-openai
                    endpoint: https://127.0.0.1
                    credentials: client-secret
                routes: []
                """);

        assertThatThrownBy(() -> new SpringApplicationBuilder(AetherGatewayApplication.class, TokenEndpointOnTheAllowListedHost.class)
                .profiles("lite")
                .run("--server.port=0",
                        "--aether.routing.config-path=" + routing,
                        "--aether.cost-model.config-path=../cost-model.yaml",
                        "--aether.security.allowed-provider-hosts=127.0.0.1",
                        "--aether.lite.data-dir=" + tempDir.resolve("data")))
                .rootCause()
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("azure token endpoint");
    }
}
