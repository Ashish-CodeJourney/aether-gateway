package com.example.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.cost.CostEstimator;
import org.junit.jupiter.api.Test;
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

    /** Aether's built-in list prices the hosted models; a model on the reader's own machine has no list price. */
    @Test
    void theHostedModelsArePricedWithoutAPriceListOfOurOwn() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(SupportApplication.class)
                .profiles("providers")
                .properties("server.port=0", "SUPPORT_ROUTE=anthropic-first")
                .run()) {
            CostEstimator costs = context.getBean(CostEstimator.class);

            assertThat(costs.estimate("anthropic", "claude-haiku-5-5", Usage.of(1_000, 500)).amountUsd()).isPresent();
            assertThat(costs.estimate("openai-compatible", "gpt-4.1-mini", Usage.of(1_000, 500)).amountUsd()).isPresent();
            assertThat(costs.estimate("ollama", "llama3.2", Usage.of(1_000, 500)).amountUsd()).isEmpty();
        }
    }
}
