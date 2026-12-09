package com.aether.gateway.core.domain.eval;

import java.math.BigDecimal;

/** Issue #30: a judge model's grade for one output; {@code costUsd} is null when the judge route is not priced. */
public record JudgeVerdict(boolean passed, String reason, long latencyMs, BigDecimal costUsd) {
}
