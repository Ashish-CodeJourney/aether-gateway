package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.core.port.CustomerBudgetStorePort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.Map;

public class SqliteCustomerBudgetStore implements CustomerBudgetStorePort {

    static final String DEFAULT_CUSTOMER = "*";

    private final SqliteDatabase database;

    public SqliteCustomerBudgetStore(SqliteDatabase database) {
        this.database = database;
    }

    @Override
    public CustomerBudgets find(String keyId) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT customer_id, monthly_usd FROM api_key_customer_budget WHERE api_key_id = ?")) {
                select.setString(1, keyId);
                try (ResultSet rs = select.executeQuery()) {
                    Map<String, BigDecimal> rows = new HashMap<>();
                    while (rs.next()) {
                        rows.put(rs.getString("customer_id"), new BigDecimal(rs.getString("monthly_usd")));
                    }
                    BigDecimal defaultUsd = rows.remove(DEFAULT_CUSTOMER);
                    return defaultUsd == null && rows.isEmpty() ? CustomerBudgets.NONE : new CustomerBudgets(defaultUsd, rows);
                }
            }
        });
    }

    @Override
    public void save(String keyId, CustomerBudgets budgets) {
        Map<String, BigDecimal> rows = new HashMap<>(budgets.overrides());
        if (budgets.defaultMonthlyUsd() != null) {
            rows.put(DEFAULT_CUSTOMER, budgets.defaultMonthlyUsd());
        }
        database.write(c -> {
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM api_key_customer_budget WHERE api_key_id = ?")) {
                delete.setString(1, keyId);
                delete.executeUpdate();
            }
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT INTO api_key_customer_budget (api_key_id, customer_id, monthly_usd) VALUES (?, ?, ?)")) {
                for (Map.Entry<String, BigDecimal> row : rows.entrySet()) {
                    insert.setString(1, keyId);
                    insert.setString(2, row.getKey());
                    insert.setString(3, row.getValue().toPlainString());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            return null;
        });
    }
}
