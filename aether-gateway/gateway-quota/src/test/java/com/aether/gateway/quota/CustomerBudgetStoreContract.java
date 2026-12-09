package com.aether.gateway.quota;

import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.core.port.CustomerBudgetStorePort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class CustomerBudgetStoreContract {

    protected abstract CustomerBudgetStorePort store();

    protected abstract String existingKeyId();

    @Test
    void aKeyWithNothingStoredHasNoCustomerBudgets() {
        assertThat(store().find(existingKeyId())).isEqualTo(CustomerBudgets.NONE);
    }

    @Test
    void storedBudgetsAreReturnedForThatKey() {
        String keyId = existingKeyId();
        CustomerBudgets budgets = new CustomerBudgets(new BigDecimal("25.50"), Map.of("acme", new BigDecimal("100")));

        store().save(keyId, budgets);

        CustomerBudgets found = store().find(keyId);
        assertThat(found.defaultMonthlyUsd()).isEqualByComparingTo("25.50");
        assertThat(found.overrides()).containsOnlyKeys("acme");
        assertThat(found.overrides().get("acme")).isEqualByComparingTo("100");
    }

    @Test
    void savingAgainReplacesDefaultAndOverrides() {
        String keyId = existingKeyId();
        store().save(keyId, new CustomerBudgets(new BigDecimal("10"), Map.of("acme", BigDecimal.ONE, "globex", BigDecimal.TEN)));

        store().save(keyId, new CustomerBudgets(null, Map.of("initech", new BigDecimal("3"))));

        CustomerBudgets found = store().find(keyId);
        assertThat(found.defaultMonthlyUsd()).isNull();
        assertThat(found.overrides()).containsOnlyKeys("initech");
    }

    @Test
    void savingNoneClearsEverything() {
        String keyId = existingKeyId();
        store().save(keyId, new CustomerBudgets(new BigDecimal("10"), Map.of("acme", BigDecimal.ONE)));

        store().save(keyId, CustomerBudgets.NONE);

        assertThat(store().find(keyId)).isEqualTo(CustomerBudgets.NONE);
    }

    @Test
    void budgetsAreScopedToTheirKey() {
        store().save(existingKeyId(), new CustomerBudgets(BigDecimal.TEN, Map.of()));

        assertThat(store().find(existingKeyId())).isEqualTo(CustomerBudgets.NONE);
    }
}
