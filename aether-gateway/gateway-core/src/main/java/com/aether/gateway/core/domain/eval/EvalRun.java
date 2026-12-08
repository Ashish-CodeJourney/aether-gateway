package com.aether.gateway.core.domain.eval;

import java.time.Instant;
import java.util.List;

/** Issue #30: one stored evaluation of a prompt version over its suite. */
public record EvalRun(
        String id,
        String promptName,
        int version,
        String model,
        double minScore,
        List<EvalCaseResult> results,
        Instant createdAt) {

    public EvalRun {
        results = List.copyOf(results);
    }

    public double score() {
        return results.isEmpty() ? 0 : (double) results.stream().filter(EvalCaseResult::passed).count() / results.size();
    }

    public boolean passed() {
        return !results.isEmpty() && score() >= minScore;
    }
}
