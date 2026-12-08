package com.aether.gateway.core.domain.eval;

import java.util.List;

/** Issue #30: a prompt's golden cases, and whether promoting a version requires a passing evaluation. */
public record EvaluationSuite(String promptName, List<EvalCase> cases, boolean gateRequired) {

    public EvaluationSuite {
        cases = List.copyOf(cases);
    }
}
