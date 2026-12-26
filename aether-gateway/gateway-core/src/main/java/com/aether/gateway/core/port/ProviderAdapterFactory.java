package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.provider.ProviderDefinition;

import java.util.Optional;

/**
 * Issue #170 (ADR-034): builds the {@link ProviderAdapter} for a provider
 * in routing.yaml, or declines with an empty result when the provider's
 * {@code type} is not one this factory knows. The gateway and the Spring
 * Boot starter ask every factory registered as a bean, in order, before
 * the built-in one, so an application adds a provider type - or replaces
 * a built-in one - by registering a factory.
 */
@FunctionalInterface
public interface ProviderAdapterFactory {

    Optional<ProviderAdapter> create(ProviderDefinition provider, ProviderAdapterContext context);
}
