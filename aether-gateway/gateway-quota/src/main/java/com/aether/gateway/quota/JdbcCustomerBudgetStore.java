package com.aether.gateway.quota;

import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.core.port.CustomerBudgetStorePort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class JdbcCustomerBudgetStore implements CustomerBudgetStorePort {

    private static final String DEFAULT_CUSTOMER = "*";

    private final JdbcClient jdbcClient;
    private final TransactionTemplate transaction;

    public JdbcCustomerBudgetStore(JdbcClient jdbcClient, PlatformTransactionManager transactionManager) {
        this.jdbcClient = jdbcClient;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    private record Row(String customerId, BigDecimal monthlyUsd) {
    }

    @Override
    public CustomerBudgets find(String keyId) {
        Map<String, BigDecimal> rows = new HashMap<>();
        jdbcClient.sql("SELECT customer_id, monthly_usd FROM api_key_customer_budget WHERE api_key_id = :keyId")
                .param("keyId", UUID.fromString(keyId))
                .query((rs, rowNum) -> new Row(rs.getString("customer_id"), rs.getBigDecimal("monthly_usd")))
                .list()
                .forEach(row -> rows.put(row.customerId(), row.monthlyUsd()));
        BigDecimal defaultUsd = rows.remove(DEFAULT_CUSTOMER);
        return defaultUsd == null && rows.isEmpty() ? CustomerBudgets.NONE : new CustomerBudgets(defaultUsd, rows);
    }

    @Override
    public void save(String keyId, CustomerBudgets budgets) {
        UUID id = UUID.fromString(keyId);
        Map<String, BigDecimal> rows = new HashMap<>(budgets.overrides());
        if (budgets.defaultMonthlyUsd() != null) {
            rows.put(DEFAULT_CUSTOMER, budgets.defaultMonthlyUsd());
        }
        transaction.executeWithoutResult(status -> {
            jdbcClient.sql("DELETE FROM api_key_customer_budget WHERE api_key_id = :keyId").param("keyId", id).update();
            rows.forEach((customerId, monthlyUsd) -> jdbcClient.sql("""
                            INSERT INTO api_key_customer_budget (api_key_id, customer_id, monthly_usd)
                            VALUES (:keyId, :customerId, :monthlyUsd)
                            """)
                    .param("keyId", id)
                    .param("customerId", customerId)
                    .param("monthlyUsd", monthlyUsd)
                    .update());
        });
    }
}
