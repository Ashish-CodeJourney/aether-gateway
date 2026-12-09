package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CustomerBudgetsTest {

    @Test
    void noBudgetsLimitNoCustomer() {
        assertThat(CustomerBudgets.NONE.limitFor("acme")).isEmpty();
        assertThat(CustomerBudgets.NONE.isEmpty()).isTrue();
    }

    @Test
    void anOverrideWinsOverTheDefault() {
        CustomerBudgets budgets = new CustomerBudgets(new BigDecimal("10"), Map.of("acme", new BigDecimal("50")));

        assertThat(budgets.limitFor("acme")).contains(new BigDecimal("50"));
        assertThat(budgets.limitFor("globex")).contains(new BigDecimal("10"));
        assertThat(budgets.isEmpty()).isFalse();
    }

    @Test
    void withoutADefaultOnlyOverriddenCustomersAreLimited() {
        CustomerBudgets budgets = new CustomerBudgets(null, Map.of("acme", new BigDecimal("5")));

        assertThat(budgets.limitFor("acme")).contains(new BigDecimal("5"));
        assertThat(budgets.limitFor("globex")).isEmpty();
    }

    @Test
    void aRequestWithoutACustomerIsNeverLimited() {
        CustomerBudgets budgets = new CustomerBudgets(new BigDecimal("10"), Map.of());

        assertThat(budgets.limitFor(null)).isEmpty();
    }

    @Test
    void negativeAmountsAreRefused() {
        assertThatThrownBy(() -> new CustomerBudgets(new BigDecimal("-1"), Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CustomerBudgets(null, Map.of("acme", new BigDecimal("-0.01"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void overrideCustomerIdsFollowTheAttributionHeaderRules() {
        assertThatThrownBy(() -> new CustomerBudgets(null, Map.of("not valid!", BigDecimal.ONE)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
