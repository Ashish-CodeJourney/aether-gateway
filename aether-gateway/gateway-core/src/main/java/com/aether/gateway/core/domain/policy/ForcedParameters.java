package com.aether.gateway.core.domain.policy;

/** Issue #32: request parameters a {@code force} rule overrides; null leaves the client's value alone. */
public record ForcedParameters(Double temperature, Integer maxTokens, Double topP) {

    public static final ForcedParameters NONE = new ForcedParameters(null, null, null);

    public ForcedParameters {
        if (temperature != null && (temperature < 0 || temperature > 2)) {
            throw new IllegalArgumentException("forced temperature must be between 0 and 2 (got " + temperature + ")");
        }
        if (maxTokens != null && maxTokens < 1) {
            throw new IllegalArgumentException("forced max_tokens must be at least 1 (got " + maxTokens + ")");
        }
        if (topP != null && (topP < 0 || topP > 1)) {
            throw new IllegalArgumentException("forced top_p must be between 0 and 1 (got " + topP + ")");
        }
    }

    public boolean isEmpty() {
        return temperature == null && maxTokens == null && topP == null;
    }

    /** Values already set here win: the earlier force rule decides. */
    ForcedParameters orElse(ForcedParameters later) {
        return new ForcedParameters(
                temperature != null ? temperature : later.temperature,
                maxTokens != null ? maxTokens : later.maxTokens,
                topP != null ? topP : later.topP);
    }
}
