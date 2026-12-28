package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ResponseFormat;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.DefaultStructuredOutputChatOptions;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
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
 * <p>An option the provider that answers has no equivalent for is left
 * out and named in the response's metadata, under
 * {@link AetherMetadata#IGNORED_PARAMETERS}. With
 * {@code strictParameters} such a provider is passed over instead, and a
 * call no provider of the route supports whole is refused.
 */
public final class AetherChatOptions implements ToolCallingChatOptions, StructuredOutputChatOptions {

    private final String model;
    private final Double temperature;
    private final Double topP;
    private final Integer topK;
    private final Integer maxTokens;
    private final List<String> stopSequences;
    private final Long seed;
    private final AetherToolChoice toolChoice;
    private final ResponseFormat responseFormat;
    private final Double frequencyPenalty;
    private final Double presencePenalty;
    private final Map<String, Integer> logitBias;
    private final Boolean parallelToolCalls;
    private final Boolean strictParameters;
    private final List<ToolCallback> toolCallbacks;
    private final Map<String, Object> toolContext;

    private AetherChatOptions(
            String model, Double temperature, Double topP, Integer topK, Integer maxTokens, List<String> stopSequences, Long seed,
            AetherToolChoice toolChoice, ResponseFormat responseFormat, Double frequencyPenalty, Double presencePenalty,
            Map<String, Integer> logitBias, Boolean parallelToolCalls, Boolean strictParameters, List<ToolCallback> toolCallbacks,
            Map<String, Object> toolContext) {
        this.model = model;
        this.temperature = temperature;
        this.topP = topP;
        this.topK = topK;
        this.maxTokens = maxTokens;
        this.stopSequences = stopSequences == null ? null : List.copyOf(stopSequences);
        this.seed = seed;
        this.toolChoice = toolChoice;
        this.responseFormat = responseFormat;
        this.frequencyPenalty = frequencyPenalty;
        this.presencePenalty = presencePenalty;
        this.logitBias = logitBias == null ? null : Map.copyOf(logitBias);
        this.parallelToolCalls = parallelToolCalls;
        this.strictParameters = strictParameters;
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

    /** Null leaves the choice to the provider, which is {@link AetherToolChoice#AUTO} everywhere. */
    public AetherToolChoice getToolChoice() {
        return toolChoice;
    }

    /** Null asks for text. */
    public ResponseFormat getResponseFormat() {
        return responseFormat;
    }

    /** The JSON schema the answer must follow, when the response format is one. */
    @Override
    public String getOutputSchema() {
        return responseFormat instanceof ResponseFormat.JsonSchema schema ? schema.schemaJson() : null;
    }

    @Override
    public Double getFrequencyPenalty() {
        return frequencyPenalty;
    }

    @Override
    public Double getPresencePenalty() {
        return presencePenalty;
    }

    /** Token ids, as the provider's tokenizer numbers them, and how much likelier (up to 100) or less likely (down to -100) each becomes. */
    public Map<String, Integer> getLogitBias() {
        return logitBias;
    }

    /** False asks for at most one tool call per answer; null leaves it to the provider. */
    public Boolean getParallelToolCalls() {
        return parallelToolCalls;
    }

    /** True refuses a call rather than have a provider ignore one of its options or change its value. */
    public Boolean getStrictParameters() {
        return strictParameters;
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
                .toolChoice(toolChoice)
                .responseFormat(responseFormat)
                .frequencyPenalty(frequencyPenalty)
                .presencePenalty(presencePenalty)
                .logitBias(logitBias)
                .parallelToolCalls(parallelToolCalls)
                .strictParameters(strictParameters)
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
                && Objects.equals(toolChoice, that.toolChoice)
                && Objects.equals(responseFormat, that.responseFormat)
                && Objects.equals(frequencyPenalty, that.frequencyPenalty)
                && Objects.equals(presencePenalty, that.presencePenalty)
                && Objects.equals(logitBias, that.logitBias)
                && Objects.equals(parallelToolCalls, that.parallelToolCalls)
                && Objects.equals(strictParameters, that.strictParameters)
                && Objects.equals(toolCallbacks, that.toolCallbacks)
                && Objects.equals(toolContext, that.toolContext);
    }

    @Override
    public int hashCode() {
        return Objects.hash(model, temperature, topP, topK, maxTokens, stopSequences, seed, toolChoice, responseFormat, frequencyPenalty,
                presencePenalty, logitBias, parallelToolCalls, strictParameters, toolCallbacks, toolContext);
    }

    @Override
    public String toString() {
        return "AetherChatOptions[model=" + model + ", temperature=" + temperature + ", topP=" + topP + ", topK=" + topK
                + ", maxTokens=" + maxTokens + ", stopSequences=" + stopSequences + ", seed=" + seed + ", toolChoice=" + toolChoice
                + ", responseFormat=" + responseFormat + ", frequencyPenalty=" + frequencyPenalty + ", presencePenalty=" + presencePenalty
                + ", logitBias=" + logitBias + ", parallelToolCalls=" + parallelToolCalls + ", strictParameters=" + strictParameters + "]";
    }

    /**
     * Extends Spring AI's own tool-calling builder so that
     * {@code combineWith} merges the portable fields of any other
     * options builder, which is how {@code ChatClient} lays a request's
     * options over a model's defaults.
     */
    public static final class Builder extends DefaultToolCallingChatOptions.Builder<Builder>
            implements StructuredOutputChatOptions.Builder<Builder> {

        private static final String SCHEMA_NAME = "response";

        private Long seed;
        private AetherToolChoice toolChoice;
        private ResponseFormat responseFormat;
        private Map<String, Integer> logitBias;
        private Boolean parallelToolCalls;
        private Boolean strictParameters;

        private Builder() {
        }

        public Builder seed(Long seed) {
            this.seed = seed;
            return this;
        }

        public Builder toolChoice(AetherToolChoice toolChoice) {
            this.toolChoice = toolChoice;
            return this;
        }

        public Builder responseFormat(ResponseFormat responseFormat) {
            this.responseFormat = responseFormat;
            return this;
        }

        public Builder logitBias(Map<String, Integer> logitBias) {
            this.logitBias = logitBias;
            return this;
        }

        public Builder parallelToolCalls(Boolean parallelToolCalls) {
            this.parallelToolCalls = parallelToolCalls;
            return this;
        }

        public Builder strictParameters(Boolean strictParameters) {
            this.strictParameters = strictParameters;
            return this;
        }

        /** Asks for JSON that follows this schema, strictly where the provider can enforce it; null asks for text again. */
        @Override
        public Builder outputSchema(String outputSchema) {
            this.responseFormat = outputSchema == null ? null : new ResponseFormat.JsonSchema(SCHEMA_NAME, outputSchema, true);
            return this;
        }

        @Override
        public Builder combineWith(ChatOptions.Builder<?> other) {
            super.combineWith(other);
            if (other instanceof Builder that) {
                this.seed = that.seed != null ? that.seed : seed;
                this.toolChoice = that.toolChoice != null ? that.toolChoice : toolChoice;
                this.responseFormat = that.responseFormat != null ? that.responseFormat : responseFormat;
                this.logitBias = that.logitBias != null ? that.logitBias : logitBias;
                this.parallelToolCalls = that.parallelToolCalls != null ? that.parallelToolCalls : parallelToolCalls;
                this.strictParameters = that.strictParameters != null ? that.strictParameters : strictParameters;
            }
            if (other instanceof DefaultStructuredOutputChatOptions.Builder<?> portable && portable.build().getOutputSchema() != null) {
                outputSchema(portable.build().getOutputSchema());
            }
            return this;
        }

        @Override
        public AetherChatOptions build() {
            return new AetherChatOptions(model, temperature, topP, topK, maxTokens, stopSequences, seed, toolChoice, responseFormat, frequencyPenalty,
                    presencePenalty, logitBias, parallelToolCalls, strictParameters, toolCallbacks, toolContext);
        }
    }
}
