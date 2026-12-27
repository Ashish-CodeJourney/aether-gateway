package com.aether.gateway.core.domain.provider;

/**
 * Issue #198: something about a provider in the loaded routing policy
 * that keeps it from serving requests as configured. {@code detail}
 * names settings, variables and stored credentials, never a secret.
 */
public record ProviderProblem(String provider, Kind kind, String detail) {

    public enum Kind {
        /** The gateway has no credentials to call the provider with. */
        CREDENTIALS_MISSING,
        /** Issue #199: a host of the provider has not resolved yet, so its addresses are unchecked and it is not called. */
        ADDRESS_UNVERIFIED,
        /** Issue #199: a host of the provider resolves to an address the gateway may not open, so it is not called. */
        ADDRESS_REFUSED
    }
}
