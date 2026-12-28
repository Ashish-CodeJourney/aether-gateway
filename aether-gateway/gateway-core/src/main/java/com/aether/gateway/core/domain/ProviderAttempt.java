package com.aether.gateway.core.domain;

import java.util.Set;

/**
 * One try on one provider.
 *
 * @param model the provider's own model name
 * @param number counts the attempts of one request, from 1
 * @param ignoredParameters the parameters the request asks for that this provider has no equivalent
 *     for, left out of the call
 */
public record ProviderAttempt(String provider, String model, int number, Set<RequestParameter> ignoredParameters) {
    public ProviderAttempt {
        ignoredParameters = RequestParameter.copyOf(ignoredParameters);
    }

    /** An attempt that leaves nothing out. */
    public ProviderAttempt(String provider, String model, int number) {
        this(provider, model, number, Set.of());
    }
}
