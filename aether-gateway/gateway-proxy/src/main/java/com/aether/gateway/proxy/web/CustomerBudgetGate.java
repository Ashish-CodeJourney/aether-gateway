package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.core.port.CustomerBudgetStorePort;
import com.aether.gateway.core.port.CustomerSpendPort;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Optional;

/**
 * Issue #109: holds a request against its end customer's monthly dollar
 * budget on its key. Admission reserves the estimated cost atomically;
 * every admitted request must later be {@link #release}d, and its actual
 * cost {@link #charge}d. Requests without a customer, or whose customer has
 * no budget, pass untouched and are never counted.
 */
public final class CustomerBudgetGate {

    public static final String ERROR_CODE = "customer_budget_exceeded";
    public static final CustomerBudgetGate NONE = new CustomerBudgetGate(CustomerBudgetStorePort.EMPTY, CustomerSpendPort.UNLIMITED);

    private final CustomerBudgetStorePort budgets;
    private final CustomerSpendPort spend;

    public CustomerBudgetGate(CustomerBudgetStorePort budgets, CustomerSpendPort spend) {
        this.budgets = budgets;
        this.spend = spend;
    }

    enum Admission {
        /** No budget applies: there is nothing to renew. */
        UNLIMITED,
        HELD,
        REFUSED
    }

    public boolean admit(String keyId, RequestAttribution attribution, String requestId, BigDecimal estimateUsd) {
        return hold(keyId, attribution, requestId, estimateUsd) != Admission.REFUSED;
    }

    Admission hold(String keyId, RequestAttribution attribution, String requestId, BigDecimal estimateUsd) {
        return limitFor(keyId, attribution)
                .map(limit -> spend.reserve(keyId, attribution.customerId(), requestId, limit, estimateUsd) ? Admission.HELD : Admission.REFUSED)
                .orElse(Admission.UNLIMITED);
    }

    public void release(String requestId) {
        spend.release(requestId);
    }

    /** Keeps what running requests hold, which would age out otherwise. */
    void renewAll(Collection<String> requestIds) {
        spend.renewAll(requestIds);
    }

    public void charge(String keyId, RequestAttribution attribution, BigDecimal costUsd) {
        if (costUsd.signum() > 0 && limitFor(keyId, attribution).isPresent()) {
            spend.charge(keyId, attribution.customerId(), costUsd);
        }
    }

    public String exceededMessage(RequestAttribution attribution) {
        return "Customer '" + attribution.customerId() + "' has reached its monthly budget on this key; "
                + "the request was not sent to any provider.";
    }

    private Optional<BigDecimal> limitFor(String keyId, RequestAttribution attribution) {
        if (keyId == null || attribution.customerId() == null) {
            return Optional.empty();
        }
        return budgets.find(keyId).limitFor(attribution.customerId());
    }
}
