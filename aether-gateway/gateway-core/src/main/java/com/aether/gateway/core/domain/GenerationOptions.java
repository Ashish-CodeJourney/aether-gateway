package com.aether.gateway.core.domain;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * How the answer is to be generated. Null, or empty for {@code stop} and
 * {@code logitBias}, means the caller did not say, and nothing is sent to
 * the provider.
 *
 * @param frequencyPenalty from -2 to 2, positive values make the model repeat itself less
 * @param presencePenalty from -2 to 2, positive values make the model move to new topics
 * @param logitBias a bias from -100 to 100 for each token id of the provider's own tokenizer
 * @param parallelToolCalls false asks for at most one tool call in an answer
 * @param strict true refuses the request when no provider on its route applies every parameter it
 *     asks for as asked; false, the default, leaves out what the provider does not support and reports it
 */
public record GenerationOptions(
        Integer maxTokens, List<String> stop, Double topP, Integer topK, Long seed,
        Double frequencyPenalty, Double presencePenalty, Map<String, Integer> logitBias, Boolean parallelToolCalls, boolean strict) {

    public static final GenerationOptions NONE = new GenerationOptions(null, List.of(), null, null, null);

    private static final double MAX_PENALTY = 2;
    private static final int MAX_BIAS = 100;

    public GenerationOptions {
        if (maxTokens != null && maxTokens < 1) {
            throw new IllegalArgumentException("max_tokens must be at least 1 (got " + maxTokens + ")");
        }
        if (topP != null && (topP < 0 || topP > 1)) {
            throw new IllegalArgumentException("top_p must be between 0 and 1 (got " + topP + ")");
        }
        if (topK != null && topK < 1) {
            throw new IllegalArgumentException("top_k must be at least 1 (got " + topK + ")");
        }
        requirePenalty("frequency_penalty", frequencyPenalty);
        requirePenalty("presence_penalty", presencePenalty);
        stop = stop == null ? List.of() : List.copyOf(stop);
        logitBias = logitBias == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(logitBias));
        logitBias.forEach(GenerationOptions::requireBias);
    }

    public GenerationOptions(Integer maxTokens, List<String> stop, Double topP, Integer topK, Long seed) {
        this(maxTokens, stop, topP, topK, seed, null, null, null, null, false);
    }

    public boolean isEmpty() {
        return equals(NONE);
    }

    public GenerationOptions withMaxTokens(Integer maxTokens) {
        return new GenerationOptions(maxTokens, stop, topP, topK, seed, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, strict);
    }

    public GenerationOptions withStop(List<String> stop) {
        return new GenerationOptions(maxTokens, stop, topP, topK, seed, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, strict);
    }

    public GenerationOptions withTopP(Double topP) {
        return new GenerationOptions(maxTokens, stop, topP, topK, seed, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, strict);
    }

    public GenerationOptions withTopK(Integer topK) {
        return new GenerationOptions(maxTokens, stop, topP, topK, seed, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, strict);
    }

    public GenerationOptions withSeed(Long seed) {
        return new GenerationOptions(maxTokens, stop, topP, topK, seed, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, strict);
    }

    public GenerationOptions withFrequencyPenalty(Double frequencyPenalty) {
        return new GenerationOptions(maxTokens, stop, topP, topK, seed, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, strict);
    }

    public GenerationOptions withPresencePenalty(Double presencePenalty) {
        return new GenerationOptions(maxTokens, stop, topP, topK, seed, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, strict);
    }

    public GenerationOptions withLogitBias(Map<String, Integer> logitBias) {
        return new GenerationOptions(maxTokens, stop, topP, topK, seed, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, strict);
    }

    public GenerationOptions withParallelToolCalls(Boolean parallelToolCalls) {
        return new GenerationOptions(maxTokens, stop, topP, topK, seed, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, strict);
    }

    public GenerationOptions withStrict(boolean strict) {
        return new GenerationOptions(maxTokens, stop, topP, topK, seed, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, strict);
    }

    private static void requirePenalty(String name, Double penalty) {
        if (penalty != null && !(Math.abs(penalty) <= MAX_PENALTY)) {
            throw new IllegalArgumentException(name + " must be between -2 and 2 (got " + penalty + ")");
        }
    }

    private static void requireBias(String token, Integer bias) {
        if (bias == null || Math.abs((long) bias) > MAX_BIAS) {
            throw new IllegalArgumentException("logit_bias values must be integers between -100 and 100 (got " + bias + ")");
        }
    }
}
