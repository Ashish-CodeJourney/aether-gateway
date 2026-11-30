package com.aether.gateway.core.domain;

import java.math.BigDecimal;

public record MonthToDateUsage(String keyId, long tokens, BigDecimal costUsd) {

    public MonthToDateUsage {
        costUsd = costUsd == null ? BigDecimal.ZERO : costUsd;
    }

    public static MonthToDateUsage none(String keyId) {
        return new MonthToDateUsage(keyId, 0, BigDecimal.ZERO);
    }
}
