package com.aether.gateway.starter;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("aether")
public record AetherProperties(
        @DefaultValue Routing routing,
        @DefaultValue CostModel costModel,
        @DefaultValue Cache cache,
        @DefaultValue Providers providers) {

    public record Routing(@DefaultValue("classpath:routing.yaml") String location) {
    }

    public record CostModel(String location) {
    }

    public record Cache(@DefaultValue("10000") int maxEntries, @DefaultValue("67108864") long maxBytes) {
    }

    public record Providers(@DefaultValue Anthropic anthropic) {
    }

    public record Anthropic(@DefaultValue("4096") int defaultMaxTokens, @DefaultValue("0") int autoCacheSystemMinChars) {
    }
}
