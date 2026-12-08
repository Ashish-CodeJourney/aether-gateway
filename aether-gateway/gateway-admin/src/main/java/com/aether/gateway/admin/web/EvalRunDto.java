package com.aether.gateway.admin.web;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

import com.aether.gateway.core.domain.eval.EvalCaseResult;
import com.aether.gateway.core.domain.eval.EvalRun;

import java.util.List;

/** Issue #30: one stored evaluation run, with every case's output, verdict, cost and latency. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record EvalRunDto(
        String id,
        String prompt,
        int version,
        String model,
        double minScore,
        double score,
        boolean passed,
        String createdAt,
        List<CaseResultDto> cases) {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record CaseResultDto(String name, boolean passed, String output, String failure, long latencyMs,
                         String costUsd, Integer inputTokens, Integer outputTokens) {

        static CaseResultDto from(EvalCaseResult result) {
            return new CaseResultDto(result.caseName(), result.passed(), result.output(), result.failure(), result.latencyMs(),
                    result.costUsd() == null ? null : result.costUsd().toPlainString(), result.inputTokens(), result.outputTokens());
        }
    }

    static EvalRunDto from(EvalRun run) {
        return new EvalRunDto(run.id(), run.promptName(), run.version(), run.model(), run.minScore(), run.score(), run.passed(),
                run.createdAt().toString(), run.results().stream().map(CaseResultDto::from).toList());
    }
}
