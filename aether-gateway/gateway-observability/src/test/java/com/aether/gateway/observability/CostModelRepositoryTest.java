package com.aether.gateway.observability;

import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.port.CostModelPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CostModelRepositoryTest {

    private static String pricing(String inputPrice) {
        return """
                models:
                  - provider: anthropic-main
                    model: claude-haiku-5-5
                    inputPricePerMillion: %s
                    outputPricePerMillion: 0.50
                """.formatted(inputPrice);
    }

    @Test
    void picksUpEditedPricesOnReload(@TempDir Path dir) throws IOException {
        Path file = Files.writeString(dir.resolve("cost-model.yaml"), pricing("0.10"));
        var repository = new CostModelRepository(file, new CostModelYamlParser());

        Files.writeString(file, pricing("0.20"));
        repository.reload();

        assertThat(repository.pricingFor("anthropic-main", "claude-haiku-5-5"))
                .hasValueSatisfying(p -> assertThat(p.inputPricePerMillion()).isEqualByComparingTo(new BigDecimal("0.20")));
    }

    @Test
    void rejectsAnInvalidCostModelAndKeepsServingTheLastGoodPrices(@TempDir Path dir) throws IOException {
        Path file = Files.writeString(dir.resolve("cost-model.yaml"), pricing("0.10"));
        var repository = new CostModelRepository(file, new CostModelYamlParser());

        Files.writeString(file, pricing("not-a-number"));

        assertThatThrownBy(repository::reload)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cost-model.yaml");
        assertThat(repository.pricingFor("anthropic-main", "claude-haiku-5-5"))
                .hasValueSatisfying(p -> assertThat(p.inputPricePerMillion()).isEqualByComparingTo(new BigDecimal("0.10")));
    }

    @Test
    void rejectsMalformedYaml(@TempDir Path dir) throws IOException {
        Path file = Files.writeString(dir.resolve("cost-model.yaml"), pricing("0.10"));
        var repository = new CostModelRepository(file, new CostModelYamlParser());

        Files.writeString(file, "models: [ {provider: x, model: ");

        assertThatThrownBy(repository::reload)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cost-model.yaml");
    }

    private static final String CATALOGUE = """
            models:
              - provider: "*"
                model: gpt-5-mini
                inputPricePerMillion: 0.25
                outputPricePerMillion: 2.00
              - provider: my-openai
                model: gpt-5-mini
                inputPricePerMillion: 0.20
                outputPricePerMillion: 1.50
            """;

    @Test
    void aWildcardEntryPricesTheModelForAnyProviderName(@TempDir Path dir) throws IOException {
        var repository = new CostModelRepository(Files.writeString(dir.resolve("cost-model.yaml"), CATALOGUE), new CostModelYamlParser());

        assertThat(repository.pricingFor("openai-main", "gpt-5-mini"))
                .hasValueSatisfying(p -> assertThat(p.inputPricePerMillion()).isEqualByComparingTo(new BigDecimal("0.25")));
    }

    @Test
    void anExactProviderEntryWinsOverTheWildcard(@TempDir Path dir) throws IOException {
        var repository = new CostModelRepository(Files.writeString(dir.resolve("cost-model.yaml"), CATALOGUE), new CostModelYamlParser());

        assertThat(repository.pricingFor("my-openai", "gpt-5-mini"))
                .hasValueSatisfying(p -> assertThat(p.inputPricePerMillion()).isEqualByComparingTo(new BigDecimal("0.20")));
    }

    @Test
    void aModelWithNoEntryAtAllIsUnpriced(@TempDir Path dir) throws IOException {
        var repository = new CostModelRepository(Files.writeString(dir.resolve("cost-model.yaml"), CATALOGUE), new CostModelYamlParser());

        assertThat(repository.pricingFor("openai-main", "gpt-unknown")).isEmpty();
    }

    private static CostModelRepository load(Path dir, List<String> warnings, String entries) throws IOException {
        return new CostModelRepository(Files.writeString(dir.resolve("cost-model.yaml"), "models:\n" + entries), new CostModelYamlParser(),
                warnings::add);
    }

    private static final String ANY_PROVIDERS_PRICE = "  - { provider: \"*\", model: m, inputPricePerMillion: 1, outputPricePerMillion: 1 }\n";

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "inputPricePerMillion: 3 | outputPricePerMillion",
            "outputPricePerMillion: 3 | inputPricePerMillion",
            "inputPricePerMillion: -3, outputPricePerMillion: 3 | inputPricePerMillion",
            "inputPricePerMillion: 3, outputPricePerMillion: -3 | outputPricePerMillion",
            "inputPricePerMillion: 3, outputPricePerMillion: 3, cacheReadPricePerMillion: -1 | cacheReadPricePerMillion"})
    void anEntryWithAMissingOrNegativePriceMakesItsModelUnpricedAndWarnsOnceNamingBoth(String prices, String side, @TempDir Path dir)
            throws IOException {
        List<String> warnings = new ArrayList<>();

        var repository = load(dir, warnings, "  - { provider: mine, model: m, " + prices + " }\n" + ANY_PROVIDERS_PRICE);

        assertThat(repository.pricingFor("mine", "m")).as("not the price listed for any provider either").isEmpty();
        assertThat(repository.hasUnusableEntryFor("mine", "m")).isTrue();
        assertThat(repository.pricingFor("another", "m")).isPresent();
        assertThat(repository.hasUnusableEntryFor("another", "m")).isFalse();
        assertThat(warnings).singleElement().asString().contains("'mine'", "'m'", side, "cost-model.yaml");
    }

    @Test
    void bothPricesMissingIsOneWarningNamingBoth(@TempDir Path dir) throws IOException {
        List<String> warnings = new ArrayList<>();

        load(dir, warnings, "  - { provider: mine, model: m }\n");

        assertThat(warnings).singleElement().asString().contains("inputPricePerMillion", "outputPricePerMillion");
    }

    @Test
    void aPriceOfZeroIsAPrice(@TempDir Path dir) throws IOException {
        List<String> warnings = new ArrayList<>();

        var repository = load(dir, warnings, "  - { provider: mine, model: m, inputPricePerMillion: 0, outputPricePerMillion: 0 }\n");

        assertThat(repository.pricingFor("mine", "m")).isPresent();
        assertThat(warnings).isEmpty();
    }

    @Test
    void anUnusableEntryIsNotFilledInFromAFallbackList(@TempDir Path dir) throws IOException {
        var own = load(dir, new ArrayList<>(), "  - { provider: mine, model: m, inputPricePerMillion: 3 }\n");
        CostModelPort both = own.withFallback((provider, model) ->
                Optional.of(new ModelPricing(provider, model, BigDecimal.ONE, BigDecimal.ONE)));

        assertThat(both.pricingFor("mine", "m")).isEmpty();
        assertThat(both.hasUnusableEntryFor("mine", "m")).isTrue();
        assertThat(both.pricingFor("mine", "other")).isPresent();
    }

    @Test
    void theLastOfTwoEntriesForAModelCounts(@TempDir Path dir) throws IOException {
        String complete = "  - { provider: mine, model: m, inputPricePerMillion: 3, outputPricePerMillion: 3 }\n";
        String incomplete = "  - { provider: mine, model: m, inputPricePerMillion: 3 }\n";

        assertThat(load(dir, new ArrayList<>(), complete + incomplete).pricingFor("mine", "m")).isEmpty();
        assertThat(load(dir, new ArrayList<>(), incomplete + complete).pricingFor("mine", "m")).isPresent();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "inputPricePerMillion: 3 | true",
            "inputPricePerMillion: 3, outputPricePerMillion: -1 | true",
            "inputPricePerMillion: 3, outputPricePerMillion: 3 | true",
            "outputPricePerMillion: 3 | false",
            "inputPricePerMillion: -3, outputPricePerMillion: 3 | false"})
    void aCallWithoutOutputNeedsOnlyTheInputPrice(String prices, boolean priced, @TempDir Path dir) throws IOException {
        CostModelPort both = load(dir, new ArrayList<>(), "  - { provider: mine, model: m, " + prices + " }\n" + ANY_PROVIDERS_PRICE)
                .withFallback((provider, model) -> Optional.of(new ModelPricing(provider, model, BigDecimal.TEN, BigDecimal.TEN)));

        assertThat(both.inputOnlyPricingFor("mine", "m").map(ModelPricing::inputPricePerMillion).map(BigDecimal::intValue))
                .isEqualTo(priced ? Optional.of(3) : Optional.empty());
        assertThat(both.inputOnlyPricingFor("mine", "other").map(ModelPricing::inputPricePerMillion)).contains(BigDecimal.TEN);
    }

    @Test
    void theWarningForAMissingOutputPriceSaysThatEmbeddingsArePricedAllTheSame(@TempDir Path dir) throws IOException {
        List<String> warnings = new ArrayList<>();

        load(dir, warnings, "  - { provider: mine, model: only-input, inputPricePerMillion: 3 }\n  - { provider: mine, model: only-output, outputPricePerMillion: 3 }\n");

        assertThat(warnings).hasSize(2);
        assertThat(warnings.get(0)).contains("'only-input'").contains("Embeddings need no output price and are priced");
        assertThat(warnings.get(1)).contains("'only-output'").doesNotContain("Embeddings");
    }
}
