package com.aether.gateway.router.routing;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Issue #198: {@code aether.routing.fail-on-missing-credentials} is on
 * and the routing file names providers the gateway has no credentials
 * for. A rejected configuration: startup fails, a reload is refused.
 */
public class MissingProviderCredentialsException extends RoutingConfigurationException {

    public MissingProviderCredentialsException(Map<String, String> reasonByProvider) {
        super("Provider credentials are missing and " + RoutingLoadOptions.FAIL_ON_MISSING_CREDENTIALS_PROPERTY + " is true: "
                + reasonByProvider.entrySet().stream()
                        .map(missing -> "provider '" + missing.getKey() + "': " + missing.getValue())
                        .collect(Collectors.joining("; ")));
    }
}
