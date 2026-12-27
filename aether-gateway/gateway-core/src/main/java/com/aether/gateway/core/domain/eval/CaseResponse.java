package com.aether.gateway.core.domain.eval;

import java.math.BigDecimal;

/** What the gateway returned for one evaluation case. */
public sealed interface CaseResponse {

    long latencyMs();

    /** {@code costUsd} is null when the route's model is not priced. */
    record Answered(String output, long latencyMs, BigDecimal costUsd, int inputTokens, int outputTokens) implements CaseResponse {
    }

    record Failed(int status, String detail, long latencyMs) implements CaseResponse {
    }
}
