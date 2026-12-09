package com.aether.gateway.admin.web;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** Issue #30: {@code POST /admin/prompts/{name}/versions/{v}/evaluate}; minScore defaults to 1.0 (every case must pass); judgeModel overrides aether.evaluation.judge-model. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record EvaluateRequestDto(String model, Double minScore, String judgeModel) {
}
