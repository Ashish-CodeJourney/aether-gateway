package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.CustomerBudgets;

/** Issue #109: each key's per-customer monthly dollar budgets; {@link CustomerBudgets#NONE} when nothing is stored. */
public interface CustomerBudgetStorePort {

    CustomerBudgetStorePort EMPTY = new CustomerBudgetStorePort() {
        @Override
        public CustomerBudgets find(String keyId) {
            return CustomerBudgets.NONE;
        }

        @Override
        public void save(String keyId, CustomerBudgets budgets) {
            throw new UnsupportedOperationException("no customer budget store is configured");
        }
    };

    CustomerBudgets find(String keyId);

    void save(String keyId, CustomerBudgets budgets);
}
