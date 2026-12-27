package com.aether.gateway.core.domain.eval;

import java.math.BigDecimal;

/** A judge model's grade for one output; {@code costUsd} is null when the judge route is not priced. */
public record JudgeVerdict(boolean passed, String reason, long latencyMs, BigDecimal costUsd) {
}
