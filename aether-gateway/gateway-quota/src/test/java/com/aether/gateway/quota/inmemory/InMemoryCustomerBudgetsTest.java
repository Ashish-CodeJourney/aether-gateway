package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.CustomerBudgetStorePort;
import com.aether.gateway.core.port.CustomerSpendPort;
import com.aether.gateway.quota.CustomerBudgetStoreContract;
import com.aether.gateway.quota.CustomerSpendContract;
import org.junit.jupiter.api.Nested;

import java.util.UUID;

class InMemoryCustomerBudgetsTest {

    @Nested
    class Store extends CustomerBudgetStoreContract {

        private final InMemoryCustomerBudgetStore store = new InMemoryCustomerBudgetStore();

        @Override
        protected CustomerBudgetStorePort store() {
            return store;
        }

        @Override
        protected String existingKeyId() {
            return UUID.randomUUID().toString();
        }
    }

    @Nested
    class Spend extends CustomerSpendContract {

        private final InMemoryCustomerSpend spend = new InMemoryCustomerSpend();

        @Override
        protected CustomerSpendPort spend() {
            return spend;
        }
    }
}
