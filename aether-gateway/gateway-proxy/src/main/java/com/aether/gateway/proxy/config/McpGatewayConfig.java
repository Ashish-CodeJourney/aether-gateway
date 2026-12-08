package com.aether.gateway.proxy.config;

import com.aether.gateway.admin.web.McpUpstreamUrlCheck;
import com.aether.gateway.router.routing.ProviderBaseUrlValidator;
import com.aether.gateway.router.routing.SsrfProtectionException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.function.UnaryOperator;

@Configuration(proxyBeanMethods = false)
public class McpGatewayConfig {

    @Bean
    public WebClient mcpWebClient() {
        return WebClient.builder().build();
    }

    @Bean
    public UnaryOperator<String> mcpCredentialEnvironment() {
        return System::getenv;
    }

    @Bean
    public McpUpstreamUrlCheck mcpUpstreamUrlCheck() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator();
        return (serverName, url) -> {
            try {
                validator.validate("mcp:" + serverName, url);
            } catch (SsrfProtectionException e) {
                throw new IllegalArgumentException("MCP server '" + serverName + "' URL is not allowed: " + e.getMessage(), e);
            }
        };
    }
}
