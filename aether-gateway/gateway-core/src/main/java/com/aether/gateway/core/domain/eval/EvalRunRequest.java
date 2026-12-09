package com.aether.gateway.core.domain.eval;

/**
 * Issue #30: which prompt version to evaluate, through which route, the score it must reach,
 * and the route alias that grades judge cases ({@code judgeModel} is null when none is configured).
 */
public record EvalRunRequest(String promptName, int version, String model, double minScore, String judgeModel) {

    public EvalRunRequest {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("an evaluation run needs a model (route alias)");
        }
        if (minScore < 0 || minScore > 1) {
            throw new IllegalArgumentException("minScore must be between 0 and 1");
        }
        judgeModel = judgeModel == null || judgeModel.isBlank() ? null : judgeModel;
    }

    public EvalRunRequest(String promptName, int version, String model, double minScore) {
        this(promptName, version, model, minScore, null);
    }
}
