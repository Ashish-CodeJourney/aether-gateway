package com.aether.gateway.proxy.config;

import com.aether.gateway.admin.web.McpUpstreamUrlCheck;
import com.aether.gateway.proxy.web.mcp.McpProxySettings;
import com.aether.gateway.router.routing.ProviderBaseUrlValidator;
import com.aether.gateway.router.routing.SsrfProtectionException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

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
    public McpProxySettings mcpProxySettings(
            @Value("${aether.mcp.max-response-bytes:10485760}") int maxResponseBytes,
            @Value("${aether.mcp.pii-screening:false}") boolean piiScreening) {
        return new McpProxySettings(maxResponseBytes, piiScreening);
    }

    @Bean
    public McpUpstreamUrlCheck mcpUpstreamUrlCheck(@Value("${aether.mcp.allowed-internal-hosts:}") String allowedInternalHosts) {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator();
        Set<String> allowed = Arrays.stream(allowedInternalHosts.split(","))
                .map(host -> host.trim().toLowerCase(Locale.ROOT))
                .filter(host -> !host.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        return (serverName, url) -> {
            if (hostOf(url).filter(allowed::contains).isPresent()) {
                return;
            }
            try {
                validator.validate("mcp:" + serverName, url);
            } catch (SsrfProtectionException e) {
                throw new IllegalArgumentException("MCP server '" + serverName + "' URL is not allowed: " + e.getMessage(), e);
            }
        };
    }

    private static Optional<String> hostOf(String url) {
        try {
            return Optional.ofNullable(URI.create(url).getHost()).map(host -> host.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
