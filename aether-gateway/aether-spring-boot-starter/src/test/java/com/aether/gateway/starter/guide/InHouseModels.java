package com.aether.gateway.starter.guide;

import com.aether.gateway.core.port.ProviderAdapterFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Optional;

@Configuration
class InHouseModels {

    @Bean
    ProviderAdapterFactory inHouseModelFactory() {
        return (provider, context) -> "in-house".equals(provider.type())
                ? Optional.of(new InHouseAdapter(provider.name(), provider.baseUrl(), context.apiKey()))
                : Optional.empty();
    }
}
