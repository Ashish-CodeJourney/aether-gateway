package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.router.credentials.CredentialsMissingProviderAdapter;
import com.aether.gateway.router.credentials.StoredCredentialProviderAdapter;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Turns a provider in routing.yaml into its
 * adapter, the same way in the gateway and in the Spring Boot starter.
 * It resolves the provider's API key - from the environment variable it
 * names, or on every call from the stored credential it references - then
 * asks each custom factory in order, and the built-in one last, for the
 * adapter. Every factory is handed the limits resolved for the provider:
 * the context's, with the provider's own {@code timeouts:} block applied.
 *
 * <p>A type that no factory accepts is a configuration error: the
 * provider is refused, naming the built-in types, so a typo stops the
 * load or reload instead of becoming a provider that fails every call.
 * Before this resolver such a type was silently built as {@code mock}.
 *
 * <p>A provider whose credentials are missing
 * ({@link #missingCredentials}) is not used. It gets a stand-in that
 * answers {@code provider_credentials_missing} without calling upstream,
 * so the router moves on instead of sending a request with no key and
 * ending the chain on the provider's 401.
 */
public final class ProviderAdapterResolver implements Function<ProviderConfig, ProviderAdapter> {

    private final List<ProviderAdapterFactory> factories;
    private final ProviderAdapterContext context;
    private final Function<String, Optional<String>> storedCredentials;
    private final ProviderCredentialCheck credentials;

    public ProviderAdapterResolver(List<ProviderAdapterFactory> customFactories, ProviderAdapterFactory builtIn,
                                   ProviderAdapterContext context, Function<String, Optional<String>> storedCredentials) {
        this.factories = Stream.concat(customFactories.stream(), Stream.of(builtIn)).toList();
        this.context = context;
        this.storedCredentials = storedCredentials;
        this.credentials = new ProviderCredentialCheck(context, storedCredentials);
    }

    /** The real environment, home directory and clock, with token endpoints held to the same private-address check as base URLs. */
    public static ProviderAdapterContext systemContext() {
        return ProviderAdapterContext.ofSystem(new ProviderBaseUrlValidator()::validate);
    }

    /**
     * The gateway used to hand a key variable that is set but blank to
     * the adapter as it was. A blank variable is now a
     * missing credential in the gateway and the starter alike, so this
     * changes nothing.
     *
     * @deprecated no longer has any effect
     */
    @Deprecated
    public ProviderAdapterResolver passingBlankApiKeysThrough() {
        return this;
    }

    /**
     * Why this provider has no credentials to call with -
     * naming the variable or stored credential and the setting that
     * points at it, never a value - or empty when it has them or needs
     * none. Stored credentials are looked up each time this is asked.
     */
    public Optional<String> missingCredentials(ProviderConfig provider) {
        return credentials.missing(provider);
    }

    @Override
    public ProviderAdapter apply(ProviderConfig provider) {
        if (provider.credentialsRef() != null) {
            return StoredCredentialProviderAdapter.passingOverWhenMissing(provider.name(), provider.credentialsRef(), storedCredentials,
                    apiKey -> withApiKey(provider, apiKey));
        }
        // Built even when it will not be used, so a type no factory
        // knows still stops the load (ADR-034) whether or not its key
        // variable happens to be set.
        ProviderAdapter built = withApiKey(provider, context.environmentVariable(provider.apiKeyEnvVar()).orElse(null));
        return missingCredentials(provider).isPresent() ? new CredentialsMissingProviderAdapter(provider.name()) : built;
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
}
