package com.aether.gateway.core.domain.cost;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.CostCalculator;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.CostModelPort;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.function.BiFunction;

/**
 * Prices an answer from what the answer itself says: the provider that
 * served it, the model that provider was called with and the tokens it
 * reported. Prices come from a {@link CostModelPort}; the arithmetic is
 * the gateway's own ({@link CostCalculator}).
 *
 * <pre>{@code
 * if (chat.complete(request) instanceof ProviderResponse.Completion answer) {
 *     costs.estimate(answer).amountUsd();   // empty when the model has no price
 * }
 * }</pre>
 */
public final class CostEstimator {

    private final CostModelPort prices;

    public CostEstimator(CostModelPort prices) {
        this.prices = Objects.requireNonNull(prices, "prices");
    }

    /** The cost of an answer that was not streamed. */
    public CostEstimate estimate(ProviderResponse.Completion answer) {
        return answer.cacheHit()
                ? new CostEstimate.CacheHit()
                : estimate(answer.servedByProvider(), answer.servedModel(), answer.response().usage());
    }

    /**
     * The cost of a stream the router returned. Ask when the stream has
     * ended: a provider reports its usage with the last chunk, and until
     * then the cost is unknown.
     */
    public CostEstimate estimate(Flow.Publisher<StreamChunk> stream) {
        return AttributedStream.attributionOf(stream)
                .map(this::estimate)
                .orElseGet(() -> new CostEstimate.Unknown("No provider has served this stream"));
    }

    /** The cost of a stream, from what it said about its route once it had ended. */
    public CostEstimate estimate(StreamAttribution stream) {
        return stream.cacheHit()
                ? new CostEstimate.CacheHit()
                : estimate(stream.servedByProvider(), stream.servedModel(), stream.usage().orElse(null));
    }

    /** The cost of an embeddings call, which needs only the input price. */
    public CostEstimate estimate(EmbeddingOutcome.Success embeddings) {
        return estimate(embeddings.servedByProvider(), embeddings.servedModel(), Usage.of(embeddings.response().promptTokens(), 0),
                prices::inputOnlyPricingFor);
    }

    /**
     * The cost of this usage on this provider and model.
     *
     * @param provider the provider's name in routing.yaml
     * @param model the model the provider was called with, not the name it reports
     * @param usage null when the provider reported none
     */
    public CostEstimate estimate(String provider, String model, Usage usage) {
        return estimate(provider, model, usage, prices::pricingFor);
    }

    private CostEstimate estimate(String provider, String model, Usage usage, BiFunction<String, String, Optional<ModelPricing>> priceOf) {
        if (provider == null || model == null) {
            return new CostEstimate.Unknown("The answer does not say which provider and model served it");
        }
        if (usage == null || (usage.promptTokens() == 0 && usage.completionTokens() == 0)) {
            return new CostEstimate.Unknown("Provider '" + provider + "' reported no usage for model '" + model + "'");
        }
        return priceOf.apply(provider, model)
                .<CostEstimate>map(pricing -> new CostEstimate.Estimated(CostCalculator.costUsd(pricing, usage)))
                .orElseGet(() -> new CostEstimate.Unknown(whyUnpriced(provider, model)));
    }

    private String whyUnpriced(String provider, String model) {
        String which = "provider '" + provider + "' model '" + model + "'";
        return prices.hasUnusableEntryFor(provider, model)
                ? "The price entry for " + which + " has a missing or negative price"
                : "No price for " + which;
    }
}
