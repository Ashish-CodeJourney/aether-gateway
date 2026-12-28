package com.aether.gateway.springai;

import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.cost.CostEstimate;
import com.aether.gateway.core.domain.cost.CostEstimator;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatResponse;

/**
 * Keys of the routing details {@link AetherChatModel} and
 * {@link AetherEmbeddingModel} add to a response's metadata, next to the
 * usage, model and id Spring AI already has a place for.
 */
public final class AetherMetadata {

    /** {@code String}: the name of the provider in routing.yaml that served the call. */
    public static final String PROVIDER = "aether.provider";

    /**
     * {@code String}: the model that provider was called with, as routing.yaml names it and as prices are
     * listed. {@link ChatResponseMetadata#getModel()} is the name the provider reports, often a dated snapshot.
     */
    public static final String MODEL = "aether.model";

    /** {@code Boolean}, on chat responses: whether the answer came from a cache, so that no provider was called for it. */
    public static final String CACHE_HIT = "aether.cache-hit";

    /**
     * {@code Integer}: how many calls were made to providers for the
     * request, on every provider tried: retries and failovers included
     * (1 when the first provider answered at once).
     */
    public static final String ATTEMPTS = "aether.attempts";

    /** {@code List<String>}: every provider tried for the call, in order; the last one served it. */
    public static final String FAILOVER_CHAIN = "aether.failover-chain";

    /**
     * {@code List<String>}: the options of the call the provider that
     * answered has no equivalent for, by their names in the chat
     * completions API ({@code frequency_penalty}); empty when it was sent
     * all of them.
     */
    public static final String IGNORED_PARAMETERS = "aether.ignored-parameters";

    private AetherMetadata() {
    }

    /**
     * What this response is estimated to have cost, in US dollars. For a
     * stream, pass the last response, the one that carries the usage.
     * Unknown for a model without a price and for a response that did not
     * come from {@link AetherChatModel}.
     *
     * <p>It is the cost of one model call. When {@code ChatClient} runs
     * tools, it returns the response of the last call only.
     */
    public static CostEstimate estimatedCost(ChatResponse response, CostEstimator costs) {
        ChatResponseMetadata metadata = response.getMetadata();
        if (Boolean.TRUE.equals(metadata.get(CACHE_HIT))) {
            return new CostEstimate.CacheHit();
        }
        Usage usage = metadata.getUsage() != null && metadata.getUsage().getNativeUsage() instanceof Usage reported ? reported : null;
        return costs.estimate(metadata.get(PROVIDER), metadata.get(MODEL), usage);
    }
}
