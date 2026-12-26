package com.aether.gateway.starter;

import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.providers.BuiltInProviderAdapters;
import com.aether.gateway.router.routing.ProviderAdapterResolver;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

final class ProviderAdapters {

    private ProviderAdapters() {
    }

    static ProviderAdapterResolver resolver(AetherProperties.Anthropic anthropic, List<ProviderAdapterFactory> customFactories,
                                            ProviderAdapterContext context, Function<String, Optional<String>> storedCredentials) {
        return new ProviderAdapterResolver(customFactories,
                new BuiltInProviderAdapters(new BuiltInProviderAdapters.Settings(
                        anthropic.defaultMaxTokens(), anthropic.autoCacheSystemMinChars())),
                context, storedCredentials);
    }
}
