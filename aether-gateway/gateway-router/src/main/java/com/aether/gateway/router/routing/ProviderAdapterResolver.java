package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.router.credentials.StoredCredentialProviderAdapter;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Issue #170 (ADR-034): turns a provider in routing.yaml into its
 * adapter, the same way in the gateway and in the Spring Boot starter.
 * It resolves the provider's API key - from the environment variable it
 * names, or on every call from the stored credential it references
 * (issue #115) - then asks each custom factory in order, and the
 * built-in one last, for the adapter.
 *
 * <p>A type nobody recognises keeps its long-standing meaning when the
 * provider has a base URL: it is built as the {@code mock} type. Without
 * a base URL there is nothing a mock could call, so the provider is
 * refused, naming the types that exist.
 */
public final class ProviderAdapterResolver implements Function<ProviderConfig, ProviderAdapter> {

    private final List<ProviderAdapterFactory> factories;
    private final ProviderAdapterContext context;
    private final Function<String, Optional<String>> storedCredentials;
    private final boolean blankApiKeysPassThrough;

    public ProviderAdapterResolver(List<ProviderAdapterFactory> customFactories, ProviderAdapterFactory builtIn,
                                   ProviderAdapterContext context, Function<String, Optional<String>> storedCredentials) {
        this(Stream.concat(customFactories.stream(), Stream.of(builtIn)).toList(), context, storedCredentials, false);
    }

    private ProviderAdapterResolver(List<ProviderAdapterFactory> factories, ProviderAdapterContext context,
                                    Function<String, Optional<String>> storedCredentials, boolean blankApiKeysPassThrough) {
        this.factories = factories;
        this.context = context;
        this.storedCredentials = storedCredentials;
        this.blankApiKeysPassThrough = blankApiKeysPassThrough;
    }

    /** The real environment, home directory and clock, with token endpoints held to the same private-address check as base URLs (F9.3). */
    public static ProviderAdapterContext systemContext() {
        return ProviderAdapterContext.ofSystem(new ProviderBaseUrlValidator()::validate);
    }

    /**
     * The gateway has always handed a key variable that is set but blank
     * to the adapter as it is, where the starter treats it as unset. Only
     * Gemini's chat calls can tell (they send an empty {@code key}
     * parameter), so the gateway keeps its behaviour through this switch
     * rather than changing it inside a refactoring.
     */
    public ProviderAdapterResolver passingBlankApiKeysThrough() {
        return new ProviderAdapterResolver(factories, context, storedCredentials, true);
    }

    @Override
    public ProviderAdapter apply(ProviderConfig provider) {
        if (provider.credentialsRef() != null) {
            return new StoredCredentialProviderAdapter(provider.name(), provider.credentialsRef(), storedCredentials,
                    apiKey -> withApiKey(provider, apiKey));
        }
        return withApiKey(provider, apiKeyFromEnvironment(provider));
    }

    /** The provider's adapter calling upstream with {@code apiKey} instead of the provider's own key. */
    public ProviderAdapter withApiKey(ProviderConfig provider, String apiKey) {
        ProviderAdapterContext forThisProvider = context.withApiKey(apiKey);
        return firstToAccept(provider, forThisProvider)
                .or(() -> provider.baseUrl() == null ? Optional.empty() : firstToAccept(asMock(provider), forThisProvider))
                .orElseThrow(() -> new IllegalArgumentException("Provider '" + provider.name() + "' has unknown type '"
                        + provider.type() + "'. Built-in types: " + String.join(", ", BuiltInProviderTypes.sorted())
                        + ". A custom type needs a ProviderAdapterFactory bean that accepts it."));
    }

    private Optional<ProviderAdapter> firstToAccept(ProviderConfig provider, ProviderAdapterContext forThisProvider) {
        return factories.stream()
                .map(factory -> factory.create(provider, forThisProvider))
                .flatMap(Optional::stream)
                .findFirst();
    }

    private static ProviderConfig asMock(ProviderConfig provider) {
        return new ProviderConfig(provider.name(), provider.baseUrl(), "mock", provider.apiKeyEnvVar(), provider.cloud(),
                provider.credentialsRef(), provider.azure());
    }

    private String apiKeyFromEnvironment(ProviderConfig provider) {
        if (blankApiKeysPassThrough) {
            return provider.apiKeyEnvVar() == null ? null : context.environment().get(provider.apiKeyEnvVar());
        }
        return context.environmentVariable(provider.apiKeyEnvVar()).orElse(null);
    }
}
