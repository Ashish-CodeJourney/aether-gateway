package com.aether.gateway.router.routing;

import java.util.Collection;

/**
 * Issue #170: a provider in routing.yaml names a {@code type} that no
 * {@link com.aether.gateway.core.port.ProviderAdapterFactory} accepts.
 * A rejected configuration, like {@link SsrfProtectionException}: the
 * load or reload is refused and the previous policy keeps serving.
 */
public class UnknownProviderTypeException extends RoutingConfigurationException {

    public UnknownProviderTypeException(String providerName, String type, Collection<String> builtInTypes) {
        super("Provider '" + providerName + "' has unknown type '" + type + "'. Built-in types: "
                + String.join(", ", builtInTypes) + ". A custom type needs a ProviderAdapterFactory bean that accepts it.");
    }
}
