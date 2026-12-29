package com.aether.gateway.starter.guide;

import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import java.nio.file.Path;
import java.util.Map;

@TestConfiguration
class HermeticProviders {

    @Bean
    ProviderAdapterContext providerAdapterContext() {
        return ProviderAdapterResolver.systemContext()
                .withEnvironment(Map.of("IN_HOUSE_API_KEY", "test-key"))
                .withUserHome(Path.of("build/empty-home"));
    }
}
