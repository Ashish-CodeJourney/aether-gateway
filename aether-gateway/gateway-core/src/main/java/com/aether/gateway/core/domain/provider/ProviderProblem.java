package com.aether.gateway.core.domain.provider;

/**
 * Issue #198: something about a provider in the loaded routing policy
 * that keeps it from serving requests as configured. {@code detail}
 * names settings, variables and stored credentials, never a secret.
 */
public record ProviderProblem(String provider, Kind kind, String detail) {

    public enum Kind {
        /** The gateway has no credentials to call the provider with. */
        CREDENTIALS_MISSING
    }
}
