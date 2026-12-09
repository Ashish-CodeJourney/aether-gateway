package com.aether.gateway.core.domain.batch;

import java.math.BigDecimal;

/** Issue #26: a settled batch's real token usage and its cost at batch prices; {@code costUsd} is null when the model is unpriced. */
public record BatchUsage(long inputTokens, long outputTokens, BigDecimal costUsd) {
}
