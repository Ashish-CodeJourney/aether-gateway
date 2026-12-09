package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.core.port.CustomerBudgetStorePort;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryCustomerBudgetStore implements CustomerBudgetStorePort {

    private final Map<String, CustomerBudgets> budgetsByKey = new ConcurrentHashMap<>();

    @Override
    public CustomerBudgets find(String keyId) {
        return budgetsByKey.getOrDefault(keyId, CustomerBudgets.NONE);
    }

    @Override
    public void save(String keyId, CustomerBudgets budgets) {
        budgetsByKey.put(keyId, budgets);
    }
}
