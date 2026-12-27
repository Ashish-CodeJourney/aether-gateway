package com.aether.gateway.router.routing;

/**
 * Issue #199: a host could not be resolved, so the private-address check
 * could not be made at all. Unlike the rest of {@link SsrfProtectionException}
 * this is not a verdict on the address: when a routing file is first
 * loaded the provider is kept, unverified and uncalled, until the host
 * resolves and passes. An explicit reload still treats it as a rejected
 * configuration.
 */
public class UnresolvableProviderHostException extends SsrfProtectionException {

    public UnresolvableProviderHostException(String message, Throwable cause) {
        super(message, cause);
    }
}
