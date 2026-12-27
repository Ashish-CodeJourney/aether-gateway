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
 * built-in one last, for the adapter. Every factory is handed the
 * limits resolved for the provider (issue #193): the context's, with the
 * provider's own {@code timeouts:} block applied.
 *
 * <p>A type that no factory accepts is a configuration error: the
 * provider is refused, naming the built-in types, so a typo stops the
 * load or reload instead of becoming a provider that fails every call.
 * Before this resolver such a type was silently built as {@code mock}.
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
        ProviderAdapterContext forThisProvider = context.withApiKey(apiKey)
                .withTimeouts(provider.timeouts().connection(context.timeouts()));
        return factories.stream()
                .map(factory -> factory.create(provider, forThisProvider))
                .flatMap(Optional::stream)
                .findFirst()
                .orElseThrow(() -> new UnknownProviderTypeException(provider.name(), provider.type(), BuiltInProviderTypes.sorted()));
    }

    private String apiKeyFromEnvironment(ProviderConfig provider) {
        if (blankApiKeysPassThrough) {
            return provider.apiKeyEnvVar() == null ? null : context.environment().get(provider.apiKeyEnvVar());
        }
        return context.environmentVariable(provider.apiKeyEnvVar()).orElse(null);
    }
}
