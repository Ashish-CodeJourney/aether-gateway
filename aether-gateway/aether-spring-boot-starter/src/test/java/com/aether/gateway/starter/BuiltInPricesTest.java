package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.observability.CostModelRepository;
import com.aether.gateway.observability.CostModelYamlParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** An application on the starter has the gateway's own price list without writing one, and can add to it or override it. */
class BuiltInPricesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class));

    @TempDir
    Path dir;

    @Test
    void withNothingConfiguredAModelHasThePriceTheGatewayShipsForIt() {
        CostModelPort gateways = new CostModelRepository(Path.of("../cost-model.yaml"), new CostModelYamlParser());

        runner.run(context -> {
            CostModelPort prices = context.getBean(CostModelPort.class);

            assertThat(prices.pricingFor("whatever", "gpt-5-mini")).isPresent().isEqualTo(gateways.pricingFor("whatever", "gpt-5-mini"));
            assertThat(prices.pricingFor("whatever", "claude-sonnet-5-5")).isPresent()
                    .isEqualTo(gateways.pricingFor("whatever", "claude-sonnet-5-5"));
            assertThat(prices.pricingFor("whatever", "a-model-nobody-listed")).isEmpty();
        });
    }

    @Test
    void theApplicationsOwnFileWinsAndTheBuiltInPricesStillCoverWhatItLeavesOut() throws IOException {
        Path own = Files.writeString(dir.resolve("prices.yaml"), """
                models:
                  - { provider: "*", model: gpt-5-mini, inputPricePerMillion: 7.00, outputPricePerMillion: 9.00 }
                  - { provider: in-house, model: house-model, inputPricePerMillion: 0.10, outputPricePerMillion: 0.20 }
                """);

        runner.withPropertyValues("aether.cost-model.location=file:" + own).run(context -> {
            CostModelPort prices = context.getBean(CostModelPort.class);

            assertThat(prices.pricingFor("whatever", "gpt-5-mini").orElseThrow().inputPricePerMillion()).isEqualByComparingTo("7");
            assertThat(prices.pricingFor("in-house", "house-model")).isPresent();
            assertThat(prices.pricingFor("whatever", "claude-sonnet-5-5")).isPresent();
        });
    }

    /** The shipped file prices this model for this provider name too, and an exact name must not beat what the application wrote. */
    @Test
    void aWildcardInTheApplicationsFileAlsoWinsOverABuiltInPriceForTheExactProviderName() throws IOException {
        Path own = Files.writeString(dir.resolve("prices.yaml"), """
                models:
                  - { provider: "*", model: gpt-4o-mini, inputPricePerMillion: 7.00, outputPricePerMillion: 9.00 }
                """);

        runner.withPropertyValues("aether.cost-model.location=file:" + own).run(context -> assertThat(
                context.getBean(CostModelPort.class).pricingFor("openai", "gpt-4o-mini").orElseThrow().inputPricePerMillion())
                .isEqualByComparingTo("7"));
    }

    @Test
    void anIncompleteEntryInTheApplicationsFileMakesTheCostUnknownRatherThanZeroOrTheBuiltInPrice() throws IOException {
        Path own = Files.writeString(dir.resolve("prices.yaml"), """
                models:
                  - { provider: "*", model: gpt-5-mini, inputPricePerMillion: 7.00 }
                """);

        runner.withPropertyValues("aether.cost-model.location=file:" + own).run(context -> {
            var cost = context.getBean(com.aether.gateway.core.domain.cost.CostEstimator.class)
                    .estimate("whatever", "gpt-5-mini", com.aether.gateway.core.domain.Usage.of(1_000, 500));

            assertThat(cost).isInstanceOf(com.aether.gateway.core.domain.cost.CostEstimate.Unknown.class);
            assertThat(cost.amountUsd()).isEmpty();
        });
    }

    @Test
    void anApplicationsOwnCostModelBeanReplacesTheBuiltInPricesAltogether() {
        CostModelPort own = (provider, model) -> "only-this".equals(model)
                ? Optional.of(new ModelPricing(provider, model, BigDecimal.ONE, BigDecimal.ONE))
                : Optional.empty();

        runner.withBean(CostModelPort.class, () -> own).run(context -> {
            assertThat(context.getBean(CostModelPort.class)).isSameAs(own);
            assertThat(context).hasSingleBean(com.aether.gateway.core.domain.cost.CostEstimator.class);
        });
    }

    private static CostModelPort fixed(String usd) {
        return (provider, model) -> Optional.of(new ModelPricing(provider, model, new BigDecimal(usd), new BigDecimal(usd)));
    }

    @Test
    void anApplicationWithTwoPriceListsStartsWithoutAnEstimatorBecauseNeitherIsTheOneToUse() {
        runner.withBean("one", CostModelPort.class, () -> fixed("1")).withBean("two", CostModelPort.class, () -> fixed("2")).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(com.aether.gateway.core.domain.cost.CostEstimator.class);
        });
    }

    @Test
    void ofTwoPriceListsTheEstimatorUsesThePrimaryOne() {
        runner.withBean("one", CostModelPort.class, () -> fixed("1"))
                .withBean("two", CostModelPort.class, () -> fixed("2"), definition -> definition.setPrimary(true))
                .run(context -> assertThat(context.getBean(com.aether.gateway.core.domain.cost.CostEstimator.class)
                        .estimate("p", "m", com.aether.gateway.core.domain.Usage.of(1_000_000, 0)).amountUsd())
                        .hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("2")));
    }

    @Test
    void aFileThatCannotBeReadAsPricesStopsTheApplicationFromStartingAndIsNamed() throws IOException {
        Path own = Files.writeString(dir.resolve("prices.yaml"), "models: [ { provider: p, model: m, inputPricePerMillion: cheap } ]");

        runner.withPropertyValues("aether.cost-model.location=file:" + own)
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause().isInstanceOf(NumberFormatException.class));
        runner.withPropertyValues("aether.cost-model.location=file:" + own)
                .run(context -> assertThat(context).getFailure().hasStackTraceContaining("prices.yaml"));
    }
}
