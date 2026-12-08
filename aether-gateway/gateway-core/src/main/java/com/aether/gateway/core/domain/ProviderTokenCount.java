package com.aether.gateway.core.domain;

/** An input-token count reported by a provider's own counting endpoint, attributed to the provider that produced it. */
public record ProviderTokenCount(int inputTokens, String provider) {
}
