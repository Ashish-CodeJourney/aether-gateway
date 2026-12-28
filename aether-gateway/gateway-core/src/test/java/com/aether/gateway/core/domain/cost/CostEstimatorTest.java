package com.aether.gateway.core.domain.cost;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.ProviderResponse.Completion;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.CostModelPort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

class CostEstimatorTest {

    /** Only "gpt-4o-mini" on "primary" has a price: 1 USD per million input tokens, 2 per million output, 0.5 for cached input. */
    private static final CostModelPort PRICES = (provider, model) -> "primary".equals(provider) && "gpt-4o-mini".equals(model)
            ? Optional.of(new ModelPricing(provider, model, new BigDecimal("1.00"), new BigDecimal("2.00"), null, new BigDecimal("0.50")))
            : Optional.empty();

    private final CostEstimator costs = new CostEstimator(PRICES);

    @Test
    void anAnswerIsPricedByTheModelItsProviderWasCalledWithNotTheNameTheProviderReports() {
        CostEstimate cost = costs.estimate(answer("primary", "gpt-4o-mini", new Usage(1_000, 500, 1_500)));

        assertThat(cost).isInstanceOf(CostEstimate.Estimated.class);
        assertThat(cost.amountUsd()).hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.002"));
    }

    @Test
    void inputTheProviderServedFromItsPromptCacheIsPricedAtTheCachedRate() {
        CostEstimate cost = costs.estimate(answer("primary", "gpt-4o-mini", Usage.withCache(200, 500, 0, 800)));

        assertThat(cost.amountUsd()).hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.0016"));
    }

    @Test
    void aModelWithNoPriceIsUnknownAndNamedAndNeverZero() {
        CostEstimate cost = costs.estimate(answer("fallback", "house-model", new Usage(1_000, 500, 1_500)));

        assertThat(cost.amountUsd()).isEmpty();
        assertThat(cost).isInstanceOfSatisfying(CostEstimate.Unknown.class,
                unknown -> assertThat(unknown.reason()).contains("fallback").contains("house-model").contains("price"));
    }

    @Test
    void anAnswerWhoseProviderReportedNoUsageIsUnknownAndNotFree() {
        assertThat(costs.estimate(answer("primary", "gpt-4o-mini", null))).isInstanceOfSatisfying(CostEstimate.Unknown.class,
                unknown -> assertThat(unknown.reason()).contains("usage"));
        assertThat(costs.estimate(answer("primary", "gpt-4o-mini", new Usage(0, 0, 0)))).isInstanceOf(CostEstimate.Unknown.class);
    }

    @Test
    void anAnswerPricedWithAnEntryThatCannotBeUsedIsUnknownAndSaysSo() {
        CostEstimator incomplete = new CostEstimator(new CostModelPort() {
            @Override
            public Optional<ModelPricing> pricingFor(String provider, String model) {
                return Optional.empty();
            }

            @Override
            public boolean hasUnusableEntryFor(String provider, String model) {
                return true;
            }
        });

        assertThat(incomplete.estimate("primary", "m", new Usage(1_000, 500, 1_500))).isInstanceOfSatisfying(CostEstimate.Unknown.class,
                unknown -> assertThat(unknown.reason()).contains("'primary'", "'m'", "missing or negative price"));
    }

    @Test
    void anEmbeddingIsPricedByTheInputPriceAlone() {
        CostEstimator inputOnly = new CostEstimator(new CostModelPort() {
            @Override
            public Optional<ModelPricing> pricingFor(String provider, String model) {
                return Optional.empty();
            }

            @Override
            public Optional<ModelPricing> inputOnlyPricingFor(String provider, String model) {
                return Optional.of(new ModelPricing(provider, model, java.math.BigDecimal.TEN, java.math.BigDecimal.ZERO));
            }

            @Override
            public boolean hasUnusableEntryFor(String provider, String model) {
                return true;
            }
        });
        var embeddings = new com.aether.gateway.core.domain.EmbeddingOutcome.Success(
                new com.aether.gateway.core.domain.EmbeddingResponse("e", java.util.List.of(), 100_000), "p", "e", 1, java.util.List.of("p"));

        assertThat(inputOnly.estimate(embeddings).amountUsd()).hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("1"));
        assertThat(inputOnly.estimate("p", "e", Usage.of(100_000, 1)).amountUsd()).isEmpty();
    }

    @Test
    void anAnswerThatDoesNotSayWhoServedItIsUnknown() {
        assertThat(costs.estimate(new Completion(response(new Usage(1_000, 500, 1_500)))).amountUsd()).isEmpty();
    }

    @Test
    void aCacheHitCostsNothingAndSaysThatIsWhy() {
        CostEstimate cost = costs.estimate(Completion.fromCache(response(new Usage(1_000, 500, 1_500))));

        assertThat(cost).isInstanceOf(CostEstimate.CacheHit.class);
        assertThat(cost.amountUsd()).hasValueSatisfying(usd -> assertThat(usd).isZero());
    }

    @Test
    void aStreamIsPricedFromItsAttribution() {
        StreamAttribution served = new StreamAttribution("primary", 1, List.of("primary"), 1, "gpt-4o-mini", Optional.empty(), false);

        assertThat(costs.estimate(served)).isInstanceOf(CostEstimate.Unknown.class);
        assertThat(costs.estimate(served.withUsage(new Usage(1_000, 500, 1_500))).amountUsd())
                .hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.002"));
        assertThat(costs.estimate(StreamAttribution.fromCache(new Usage(1_000, 500, 1_500)))).isInstanceOf(CostEstimate.CacheHit.class);
    }

    @Test
    void aStreamCanBeHandedInAsItIsOnceItHasEnded() {
        StreamAttribution served = new StreamAttribution("primary", 1, List.of("primary"), 1, "gpt-4o-mini",
                Optional.of(new Usage(1_000, 500, 1_500)), false);

        assertThat(costs.estimate(streamWith(Optional.of(served))).amountUsd())
                .hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.002"));
        assertThat(costs.estimate(streamWith(Optional.empty())).amountUsd()).isEmpty();
        Flow.Publisher<StreamChunk> notFromTheRouter = subscriber -> { };
        assertThat(costs.estimate(notFromTheRouter).amountUsd()).isEmpty();
    }

    @Test
    void anEmbeddingIsPricedByItsInputTokens() {
        EmbeddingResponse embedded = new EmbeddingResponse("gpt-4o-mini-2024", List.of(new Embedding(0, List.of(1f))), 2_000);

        assertThat(costs.estimate(new EmbeddingOutcome.Success(embedded, "primary", "gpt-4o-mini", 1, List.of("primary"))).amountUsd())
                .hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.002"));
    }

    @Test
    void costsAddUpAndOneUnknownCostMakesTheTotalUnknown() {
        CostEstimate one = new CostEstimate.Estimated(new BigDecimal("0.10"));
        CostEstimate two = new CostEstimate.Estimated(new BigDecimal("0.25"));
        CostEstimate cached = new CostEstimate.CacheHit();
        CostEstimate unknown = new CostEstimate.Unknown("no price");

        assertThat(one.plus(two).amountUsd()).hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.35"));
        assertThat(one.plus(cached)).isEqualTo(one);
        assertThat(cached.plus(one)).isEqualTo(one);
        assertThat(cached.plus(cached)).isEqualTo(cached);
        assertThat(one.plus(unknown)).isEqualTo(unknown);
        assertThat(unknown.plus(one)).isEqualTo(unknown);
        assertThat(cached.plus(unknown)).isEqualTo(unknown);
        assertThat(CostEstimate.total(List.of(one, cached, two)).amountUsd())
                .hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.35"));
        assertThat(CostEstimate.total(List.of()).amountUsd()).hasValueSatisfying(usd -> assertThat(usd).isZero());
    }

    @Test
    void onePriceListCanFallBackOnAnother() {
        CostModelPort negotiated = (provider, model) -> "gpt-4o-mini".equals(model)
                ? Optional.of(new ModelPricing(provider, model, BigDecimal.TEN, BigDecimal.TEN))
                : Optional.empty();
        CostModelPort listed = (provider, model) -> Optional.of(new ModelPricing(provider, model, BigDecimal.ONE, BigDecimal.ONE));

        CostModelPort both = negotiated.withFallback(listed);

        assertThat(both.pricingFor("p", "gpt-4o-mini").orElseThrow().inputPricePerMillion()).isEqualByComparingTo("10");
        assertThat(both.pricingFor("p", "another").orElseThrow().inputPricePerMillion()).isEqualByComparingTo("1");
    }

    private static Completion answer(String provider, String model, Usage usage) {
        return new Completion(response(usage), provider, 1, List.of(provider), 1, model, false);
    }

    private static ChatCompletionResponse response(Usage usage) {
        return new ChatCompletionResponse("c1", "chat.completion", 1, "gpt-4o-mini-2024-07-18",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "Hi"), "stop")), usage);
    }

    private static Flow.Publisher<StreamChunk> streamWith(Optional<StreamAttribution> attribution) {
        return new AttributedStream() {
            @Override
            public Optional<StreamAttribution> attribution() {
                return attribution;
            }

            @Override
            public void subscribe(Flow.Subscriber<? super StreamChunk> subscriber) {
            }
        };
    }
}
