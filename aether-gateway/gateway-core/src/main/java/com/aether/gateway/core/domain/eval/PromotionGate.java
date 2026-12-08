package com.aether.gateway.core.domain.eval;

import java.util.Locale;
import java.util.Optional;

/** Issue #30: with the gate on, an alias may only point at a version whose latest evaluation passed. */
public final class PromotionGate {

    private PromotionGate() {
    }

    public static Optional<String> refusal(Optional<EvaluationSuite> suite, Optional<EvalRun> latestRun, int version) {
        Optional<EvaluationSuite> gated = suite.filter(EvaluationSuite::gateRequired);
        if (gated.isEmpty()) {
            return Optional.empty();
        }
        String prompt = gated.get().promptName();
        if (latestRun.isEmpty()) {
            return Optional.of("version " + version + " of prompt " + prompt + " has no evaluation run; run one before promoting it");
        }
        EvalRun run = latestRun.get();
        return run.passed()
                ? Optional.empty()
                : Optional.of(String.format(Locale.ROOT, "the latest evaluation of version %d of prompt %s failed (score %.2f, minimum %.2f)",
                        version, prompt, run.score(), run.minScore()));
    }
}
