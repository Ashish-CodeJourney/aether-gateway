package com.aether.gateway.core.domain;

/** Breaker state observability, keyed by (provider, model). */
public record ProviderBreakerStatus(String provider, String model, BreakerState state) {
}
