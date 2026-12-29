package com.aether.gateway.router.routing;

import com.aether.gateway.core.port.ProviderAdapter;

/**
 * An adapter whose provider may still have to be built, which its first
 * call does. Until then it cannot say which parameters the provider
 * ignores, and {@link ProviderAdapter#ignoredParameters} names none. An
 * adapter that wraps another passes the question on.
 */
public interface BuiltByItsFirstCall {

    boolean isYetToBeBuilt();

    /**
     * Whether the provider behind this adapter is yet to be built. Once
     * the answer is no it stays no, so what the adapter says it ignores
     * after that is the truth.
     */
    static boolean isYetToBeBuilt(ProviderAdapter adapter) {
        return adapter instanceof BuiltByItsFirstCall provider && provider.isYetToBeBuilt();
    }

    /**
     * Thrown in place of a call by a provider that turned out to ignore a
     * parameter of a strict request. Nothing was sent, and nothing is
     * wrong with the provider.
     */
    final class WouldIgnoreParameterException extends RuntimeException {

        WouldIgnoreParameterException(String provider) {
            super("Provider '" + provider + "' does not support every parameter of this strict request", null, false, false);
        }
    }
}
