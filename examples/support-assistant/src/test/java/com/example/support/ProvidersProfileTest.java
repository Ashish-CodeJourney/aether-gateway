package com.example.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The real-provider profile cannot be exercised without keys, but it can be
 * loaded: an unknown provider type, a bad base URL or a route to a provider
 * that is not declared all fail at startup. No provider is called, and no
 * DNS is needed: a provider host that does not resolve is kept unverified
 * instead of stopping the application.
 */
class ProvidersProfileTest {

    @ParameterizedTest
    @ValueSource(strings = {"anthropic-first", "ollama-first", "openai-compatible-first"})
    void startsWithEachChainTheReadmeOffers(String route) {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(SupportApplication.class)
                .profiles("providers")
                .properties("server.port=0", "SUPPORT_ROUTE=" + route)
                .run()) {
            assertThat(context.getBean(SupportProperties.class).model()).isEqualTo(route);
        }
    }
}
