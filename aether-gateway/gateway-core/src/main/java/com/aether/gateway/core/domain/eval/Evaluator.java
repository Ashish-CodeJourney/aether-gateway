package com.aether.gateway.core.domain.eval;

import com.aether.gateway.core.port.EvaluationTargetPort;
import com.aether.gateway.core.port.JudgePort;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Issue #30: runs every case through the target in order and scores each one, asking the judge for judge cases. */
public final class Evaluator {

    private static final JudgePort NO_JUDGE = (model, rubric, output) -> {
        throw new IllegalStateException("no judge configured");
    };

    private Evaluator() {
    }

    public static EvalRun run(EvalRunRequest request, List<EvalCase> cases, EvaluationTargetPort target, String id, Instant now) {
        return run(request, cases, target, NO_JUDGE, id, now);
    }

    public static EvalRun run(EvalRunRequest request, List<EvalCase> cases, EvaluationTargetPort target, JudgePort judge,
                              String id, Instant now) {
        if (cases.isEmpty()) {
            throw new IllegalArgumentException("prompt " + request.promptName() + " has no evaluation cases");
        }
        List<EvalCaseResult> results = cases.stream()
                .map(c -> score(c, target.complete(request.promptName(), request.version(), request.model(), c.variables()),
                        request.judgeModel(), judge))
                .toList();
        return new EvalRun(id, request.promptName(), request.version(), request.model(), request.minScore(), results, now);
    }

    private static EvalCaseResult score(EvalCase evalCase, CaseResponse response, String judgeModel, JudgePort judge) {
        return switch (response) {
            case CaseResponse.Answered answered when evalCase.expectation() instanceof Expectation.Judge rubric && judgeModel != null ->
                    judged(evalCase, answered, judge.judge(judgeModel, rubric.value(), answered.output()));
            case CaseResponse.Answered answered -> {
                String failure = evalCase.expectation().mismatch(answered.output()).orElse(null);
                yield new EvalCaseResult(evalCase.name(), failure == null, answered.output(), failure, answered.latencyMs(),
                        answered.costUsd(), answered.inputTokens(), answered.outputTokens());
            }
            case CaseResponse.Failed failed -> new EvalCaseResult(evalCase.name(), false, null,
                    "gateway returned " + failed.status() + ": " + failed.detail(), failed.latencyMs(), null, null, null);
        };
    }

    private static EvalCaseResult judged(EvalCase evalCase, CaseResponse.Answered answered, JudgeVerdict verdict) {
        return new EvalCaseResult(evalCase.name(), verdict.passed(), answered.output(),
                verdict.passed() ? null : "judge: " + verdict.reason(),
                answered.latencyMs() + verdict.latencyMs(), add(answered.costUsd(), verdict.costUsd()),
                answered.inputTokens(), answered.outputTokens());
    }

    private static BigDecimal add(BigDecimal a, BigDecimal b) {
        if (a == null) {
            return b;
        }
        return b == null ? a : a.add(b);
    }
}
