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

    public record Routing(@DefaultValue("classpath:routing.yaml") String location) {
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
     */
    public record Security(@DefaultValue java.util.List<String> allowedProviderHosts) {
    }

    public record Anthropic(@DefaultValue("4096") int defaultMaxTokens, @DefaultValue("0") int autoCacheSystemMinChars) {
    }
}
