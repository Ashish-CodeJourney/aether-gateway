package com.aether.gateway.core.domain.eval;

import com.aether.gateway.core.port.EvaluationTargetPort;

import java.time.Instant;
import java.util.List;

/** Issue #30: runs every case through the target in order and scores each one. */
public final class Evaluator {

    private Evaluator() {
    }

    public static EvalRun run(EvalRunRequest request, List<EvalCase> cases, EvaluationTargetPort target, String id, Instant now) {
        if (cases.isEmpty()) {
            throw new IllegalArgumentException("prompt " + request.promptName() + " has no evaluation cases");
        }
        List<EvalCaseResult> results = cases.stream()
                .map(c -> score(c, target.complete(request.promptName(), request.version(), request.model(), c.variables())))
                .toList();
        return new EvalRun(id, request.promptName(), request.version(), request.model(), request.minScore(), results, now);
    }

    private static EvalCaseResult score(EvalCase evalCase, CaseResponse response) {
        return switch (response) {
            case CaseResponse.Answered answered -> {
                String failure = evalCase.expectation().mismatch(answered.output()).orElse(null);
                yield new EvalCaseResult(evalCase.name(), failure == null, answered.output(), failure, answered.latencyMs(),
                        answered.costUsd(), answered.inputTokens(), answered.outputTokens());
            }
            case CaseResponse.Failed failed -> new EvalCaseResult(evalCase.name(), false, null,
                    "gateway returned " + failed.status() + ": " + failed.detail(), failed.latencyMs(), null, null, null);
        };
    }
}
