package com.aether.gateway.starter;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("aether")
public record AetherProperties(
        @DefaultValue Routing routing,
        @DefaultValue CostModel costModel,
        @DefaultValue Cache cache,
        @DefaultValue Providers providers,
        @DefaultValue Credentials credentials) {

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

    public record Anthropic(@DefaultValue("4096") int defaultMaxTokens, @DefaultValue("0") int autoCacheSystemMinChars) {
    }
}
