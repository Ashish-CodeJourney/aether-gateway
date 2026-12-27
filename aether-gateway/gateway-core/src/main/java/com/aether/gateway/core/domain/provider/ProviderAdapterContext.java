package com.aether.gateway.core.domain.provider;

import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;

import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;

/**
 * Issue #170: everything outside routing.yaml that building a provider
 * adapter reaches for - environment variables, the home directory that
 * cloud credential files live under, the clock, the check a token
 * endpoint must pass - plus the API key already resolved for the
 * provider being built ({@code null} when it has none). A test passes
 * its own values to stay off the real environment.
 *
 * <p>Issue #193: {@code timeouts} are the limits resolved for the
 * provider being built - the global defaults with the provider's own
 * {@code timeouts:} applied. The built-in adapters configure their HTTP
 * clients from them; a custom factory should do the same with its own
 * client, so its connections are closed at the same limits.
 */
public record ProviderAdapterContext(Map<String, String> environment, Path userHome, Clock clock, EndpointValidator endpoints,
                                     String apiKey, UpstreamTimeouts timeouts) {

    /** Throws when {@code url} must not be called, for example because it resolves to a private address. */
    @FunctionalInterface
    public interface EndpointValidator {
        void validate(String description, String url);
    }

    public ProviderAdapterContext {
        environment = Map.copyOf(environment);
        timeouts = timeouts == null ? UpstreamTimeouts.DEFAULTS : timeouts;
    }

    public ProviderAdapterContext(Map<String, String> environment, Path userHome, Clock clock, EndpointValidator endpoints,
                                  String apiKey) {
        this(environment, userHome, clock, endpoints, apiKey, UpstreamTimeouts.DEFAULTS);
    }

    public ProviderAdapterContext(Map<String, String> environment, Path userHome, Clock clock, EndpointValidator endpoints) {
        this(environment, userHome, clock, endpoints, null);
    }

    public static ProviderAdapterContext ofSystem(EndpointValidator endpoints) {
        return new ProviderAdapterContext(System.getenv(), Path.of(System.getProperty("user.home")), Clock.systemUTC(), endpoints);
    }

    /** The named variable's value; empty when the name is null or the variable is unset or blank. */
    public Optional<String> environmentVariable(String name) {
        return Optional.ofNullable(name).map(environment::get).filter(value -> !value.isBlank());
    }

    public ProviderAdapterContext withApiKey(String resolvedApiKey) {
        return new ProviderAdapterContext(environment, userHome, clock, endpoints, resolvedApiKey, timeouts);
    }

    public ProviderAdapterContext withEnvironment(Map<String, String> replacement) {
        return new ProviderAdapterContext(replacement, userHome, clock, endpoints, apiKey, timeouts);
    }

    public ProviderAdapterContext withUserHome(Path replacement) {
        return new ProviderAdapterContext(environment, replacement, clock, endpoints, apiKey, timeouts);
    }

    public ProviderAdapterContext withTimeouts(UpstreamTimeouts replacement) {
        return new ProviderAdapterContext(environment, userHome, clock, endpoints, apiKey, replacement);
    }

    @Override
    public String toString() {
        return "ProviderAdapterContext[userHome=" + userHome + ", clock=" + clock + ", timeouts=" + timeouts + "]";
    }
}
