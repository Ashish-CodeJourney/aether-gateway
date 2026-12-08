package com.aether.gateway.core.domain.eval;

import java.math.BigDecimal;

/** Issue #30: the scored outcome of one case, with its cost and latency. */
public record EvalCaseResult(
        String caseName,
        boolean passed,
        String output,
        String failure,
        long latencyMs,
        BigDecimal costUsd,
        Integer inputTokens,
        Integer outputTokens) {
}
