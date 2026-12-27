package com.aether.gateway.starter;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("aether")
public record AetherProperties(
        @DefaultValue Routing routing,
        @DefaultValue CostModel costModel,
        @DefaultValue Cache cache,
        @DefaultValue Providers providers,
        @DefaultValue Credentials credentials,
        @DefaultValue Security security) {

    /**
     * Issue #198: with {@code failOnMissingCredentials} the application
     * does not start when a provider in routing.yaml has no credentials
     * (a key variable that is unset or blank, a stored credential that
     * does not resolve); by default it starts, warns once per provider
     * and passes such a provider over at request time.
     */
    public record Routing(@DefaultValue("classpath:routing.yaml") String location,
                          @DefaultValue("false") boolean failOnMissingCredentials) {
    }

    public record CostModel(String location) {
    }

    public record Cache(@DefaultValue("10000") int maxEntries, @DefaultValue("67108864") long maxBytes) {
    }

    public record Providers(@DefaultValue Anthropic anthropic) {
    }

    /** Issue #115: the master key that seals stored provider credentials; unset disables {@code credentialsRef}. */
    public record Credentials(String masterKey, @DefaultValue("primary") String masterKeyId, String retiredMasterKeys,
                              @DefaultValue("PT30S") java.time.Duration cacheTtl) {
        @Override
        public String toString() {
            return "Credentials[masterKeyId=" + masterKeyId + "]";
        }
    }

    /**
     * Issue #166: {@code allowedProviderHosts} lists the host names, IP
     * addresses and CIDR ranges a provider base URL may use even though
     * they are private (a local Ollama or vLLM); empty allows none.
     * Issue #197: {@code allowedRoutingPlaceholders}, when not empty,
     * lists the only variables a placeholder in the routing file may use.
     */
    public record Security(@DefaultValue java.util.List<String> allowedProviderHosts,
                           @DefaultValue java.util.List<String> allowedRoutingPlaceholders) {
    }

    public record Anthropic(@DefaultValue("4096") int defaultMaxTokens, @DefaultValue("0") int autoCacheSystemMinChars) {
    }
}
