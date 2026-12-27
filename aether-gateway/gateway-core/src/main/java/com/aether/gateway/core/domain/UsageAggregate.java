package com.aether.gateway.core.domain;

import java.math.BigDecimal;

/** One grouped row of {@code GET /admin/usage}. */
public record UsageAggregate(String groupValue, long requestCount, long inputTokens, long outputTokens, BigDecimal costUsd, BigDecimal savedUsd) {
}
