package com.aether.gateway.core.domain.eval;

/** Issue #30: which prompt version to evaluate, through which route, and the score it must reach. */
public record EvalRunRequest(String promptName, int version, String model, double minScore) {

    public EvalRunRequest {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("an evaluation run needs a model (route alias)");
        }
        if (minScore < 0 || minScore > 1) {
            throw new IllegalArgumentException("minScore must be between 0 and 1");
        }
    }
}
