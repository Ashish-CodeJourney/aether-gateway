package com.aether.gateway.router.routing;

/**
 * Issue #196: routing.yaml says something the gateway cannot load - a
 * provider without a setting its type requires, a route without an
 * alias. A rejected configuration, like {@link SsrfProtectionException}:
 * startup fails on it, a reload is refused with it and the previous
 * policy keeps serving.
 */
public class RoutingConfigurationException extends IllegalArgumentException {

    public RoutingConfigurationException(String message) {
        super(message);
    }

    public RoutingConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
