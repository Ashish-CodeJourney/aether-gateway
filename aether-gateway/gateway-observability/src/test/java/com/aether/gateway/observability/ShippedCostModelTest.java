package com.aether.gateway.observability;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ShippedCostModelTest {

    private final CostModelRepository shipped =
            new CostModelRepository(Path.of("../cost-model.yaml").toAbsolutePath().normalize(), new CostModelYamlParser());

    @Test
    void theLiteModeEchoModelIsPricedAtZeroSoItIsNeverFlaggedAsUnpriced() {
        assertThat(shipped.pricingFor("echo", "echo-1")).isPresent();
    }

    @Test
    void catalogueModelsArePricedWhateverTheProviderIsCalled() {
        assertThat(shipped.pricingFor("whatever-openai", "gpt-5-mini")).isPresent();
        assertThat(shipped.pricingFor("my-gemini", "gemini-3.5-flash-lite")).isPresent();
        assertThat(shipped.pricingFor("bedrock-us", "claude-sonnet-5-5")).isPresent();
        assertThat(shipped.pricingFor("xai", "grok-4.3")).isPresent();
        assertThat(shipped.pricingFor("groq", "openai/gpt-oss-120b")).isPresent();
        assertThat(shipped.pricingFor("deepseek", "deepseek-flash")).isPresent();
        assertThat(shipped.pricingFor("mistral", "mistral-small-latest")).isPresent();
        assertThat(shipped.pricingFor("mistral", "mistral-large-4-0")).isPresent();
    }

    @Test
    void anthropicCatalogueEntriesPriceCacheWritesAndReadsSeparately() {
        assertThat(shipped.pricingFor("anthropic-main", "claude-opus-5-5")).hasValueSatisfying(p -> {
            assertThat(p.cacheWritePricePerMillion()).isGreaterThan(p.inputPricePerMillion());
            assertThat(p.cacheReadPricePerMillion()).isLessThan(p.inputPricePerMillion());
        });
    }

    @Test
    void everyEntryIsComplete() {
        List<String> warnings = new ArrayList<>();

        new CostModelRepository(Path.of("../cost-model.yaml").toAbsolutePath().normalize(), new CostModelYamlParser(), warnings::add);

        assertThat(warnings).isEmpty();
    }
}
