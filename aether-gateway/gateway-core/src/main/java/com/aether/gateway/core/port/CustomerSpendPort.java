package com.aether.gateway.core.port;

import java.math.BigDecimal;

/**
 * Issue #109: a customer's spend this UTC month under one key, with
 * in-flight reservations, so concurrent requests cannot jointly overrun a
 * customer budget. {@link #reserve} is atomic: it admits the request only if
 * spent + reserved + estimate stays within the limit (and nothing is
 * already over it). {@link #release} drops a reservation (idempotent);
 * {@link #charge} adds a finished request's actual cost.
 */
public interface CustomerSpendPort {

    CustomerSpendPort UNLIMITED = new CustomerSpendPort() {
        @Override
        public boolean reserve(String keyId, String customerId, String requestId, BigDecimal limitUsd, BigDecimal estimateUsd) {
            return true;
        }

        @Override
        public void release(String requestId) {
        }

        @Override
        public void charge(String keyId, String customerId, BigDecimal costUsd) {
        }

        @Override
        public BigDecimal spentThisMonth(String keyId, String customerId) {
            return BigDecimal.ZERO;
        }
    };

    boolean reserve(String keyId, String customerId, String requestId, BigDecimal limitUsd, BigDecimal estimateUsd);

    void release(String requestId);

    void charge(String keyId, String customerId, BigDecimal costUsd);

    BigDecimal spentThisMonth(String keyId, String customerId);
}
