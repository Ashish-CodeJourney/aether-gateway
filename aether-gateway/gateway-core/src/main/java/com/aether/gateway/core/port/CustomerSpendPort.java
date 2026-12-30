package com.aether.gateway.core.port;

import java.math.BigDecimal;
import java.util.Collection;

/**
 * A customer's spend this UTC month under one key, with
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

    /**
     * Called every now and then while a request is running, so that its
     * reservation is kept: one that is neither renewed nor released is
     * dropped after a while, because the gateway that made it may have
     * died. Does nothing when there is none. A store that keeps every
     * reservation until it is released needs not implement it.
     */
    default void renew(String requestId) {
    }

    /**
     * {@link #renew} for many requests, usually of one customer. A store
     * that is asked over a network should answer in one round trip or a
     * few. The caller gives up a call that takes too long by interrupting it.
     */
    default void renewAll(Collection<String> requestIds) {
        requestIds.forEach(this::renew);
    }

    void charge(String keyId, String customerId, BigDecimal costUsd);

    BigDecimal spentThisMonth(String keyId, String customerId);
}
