package com.aether.gateway.springai;

import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Options of a call through {@link AetherChatModel}. {@code model} is an
 * Aether route alias (or a model name a route matches), not a provider's
 * model id: the route decides which providers are tried and which
 * upstream model each one is sent.
 *
 * <p>{@code frequencyPenalty} and {@code presencePenalty} exist because
 * Spring AI's portable options have them, but Aether's provider-neutral
 * request does not carry them; {@link AetherChatModel} refuses a call that
 * sets either instead of dropping it.
 */
public final class AetherChatOptions implements ToolCallingChatOptions {

    private final String model;
    private final Double temperature;
    private final Double topP;
    private final Integer topK;
    private final Integer maxTokens;
    private final List<String> stopSequences;
    private final Long seed;
    private final Double frequencyPenalty;
    private final Double presencePenalty;
    private final List<ToolCallback> toolCallbacks;
    private final Map<String, Object> toolContext;

    private AetherChatOptions(
            String model, Double temperature, Double topP, Integer topK, Integer maxTokens, List<String> stopSequences, Long seed,
            Double frequencyPenalty, Double presencePenalty, List<ToolCallback> toolCallbacks, Map<String, Object> toolContext) {
        this.model = model;
        this.temperature = temperature;
        this.topP = topP;
        this.topK = topK;
        this.maxTokens = maxTokens;
        this.stopSequences = stopSequences == null ? null : List.copyOf(stopSequences);
        this.seed = seed;
        this.frequencyPenalty = frequencyPenalty;
        this.presencePenalty = presencePenalty;
        this.toolCallbacks = toolCallbacks == null ? null : List.copyOf(toolCallbacks);
        this.toolContext = toolContext == null ? null : Map.copyOf(toolContext);
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public String getModel() {
        return model;
    }

    @Override
    public Double getTemperature() {
        return temperature;
    }

    @Override
    public Double getTopP() {
        return topP;
    }

    @Override
    public Integer getTopK() {
        return topK;
    }

    @Override
    public Integer getMaxTokens() {
        return maxTokens;
    }

    @Override
    public List<String> getStopSequences() {
        return stopSequences;
    }

    /** A seed for providers that support reproducible sampling. */
    public Long getSeed() {
        return seed;
    }

    @Override
    public Double getFrequencyPenalty() {
        return frequencyPenalty;
    }

    @Override
    public Double getPresencePenalty() {
        return presencePenalty;
    }

    @Override
    public List<ToolCallback> getToolCallbacks() {
        return toolCallbacks;
    }

    @Override
    public Map<String, Object> getToolContext() {
        return toolContext;
    }

    @Override
    public Builder mutate() {
        return builder()
                .model(model)
                .temperature(temperature)
                .topP(topP)
                .topK(topK)
                .maxTokens(maxTokens)
                .stopSequences(stopSequences)
                .seed(seed)
                .frequencyPenalty(frequencyPenalty)
                .presencePenalty(presencePenalty)
                .toolCallbacks(toolCallbacks)
                .toolContext(toolContext);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof AetherChatOptions that
                && Objects.equals(model, that.model)
                && Objects.equals(temperature, that.temperature)
                && Objects.equals(topP, that.topP)
                && Objects.equals(topK, that.topK)
                && Objects.equals(maxTokens, that.maxTokens)
                && Objects.equals(stopSequences, that.stopSequences)
                && Objects.equals(seed, that.seed)
                && Objects.equals(frequencyPenalty, that.frequencyPenalty)
                && Objects.equals(presencePenalty, that.presencePenalty)
                && Objects.equals(toolCallbacks, that.toolCallbacks)
                && Objects.equals(toolContext, that.toolContext);
    }

    @Override
    public int hashCode() {
        return Objects.hash(model, temperature, topP, topK, maxTokens, stopSequences, seed, frequencyPenalty, presencePenalty,
                toolCallbacks, toolContext);
    }

    @Override
    public String toString() {
        return "AetherChatOptions[model=" + model + ", temperature=" + temperature + ", topP=" + topP + ", topK=" + topK
                + ", maxTokens=" + maxTokens + ", stopSequences=" + stopSequences + ", seed=" + seed + "]";
    }

    /**
     * Extends Spring AI's own tool-calling builder so that
     * {@code combineWith} merges the portable fields of any other
     * options builder, which is how {@code ChatClient} lays a request's
     * options over a model's defaults.
     */
    public static final class Builder extends DefaultToolCallingChatOptions.Builder<Builder> {

        private Long seed;

        private Builder() {
        }

        public Builder seed(Long seed) {
            this.seed = seed;
            return this;
        }

        @Override
        public Builder combineWith(ChatOptions.Builder<?> other) {
            super.combineWith(other);
            if (other instanceof Builder that && that.seed != null) {
                this.seed = that.seed;
            }
            return this;
        }

        @Override
        public AetherChatOptions build() {
            return new AetherChatOptions(model, temperature, topP, topK, maxTokens, stopSequences, seed, frequencyPenalty, presencePenalty,
                    toolCallbacks, toolContext);
        }
    }
}
