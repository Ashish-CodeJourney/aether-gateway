package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.port.ProviderKeyMappingStorePort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.LinkedHashMap;
import java.util.Map;

public class SqliteProviderKeyMappingStore implements ProviderKeyMappingStorePort {

    private final SqliteDatabase database;

    public SqliteProviderKeyMappingStore(SqliteDatabase database) {
        this.database = database;
    }

    @Override
    public Map<String, String> find(String apiKeyId) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT provider, credential_name FROM api_key_provider_credential WHERE api_key_id = ? ORDER BY provider")) {
                select.setString(1, apiKeyId);
                try (ResultSet rs = select.executeQuery()) {
                    Map<String, String> mapping = new LinkedHashMap<>();
                    while (rs.next()) {
                        mapping.put(rs.getString("provider"), rs.getString("credential_name"));
                    }
                    return Map.copyOf(mapping);
                }
            }
        });
    }

    @Override
    public void save(String apiKeyId, Map<String, String> mapping) {
        database.write(c -> {
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM api_key_provider_credential WHERE api_key_id = ?")) {
                delete.setString(1, apiKeyId);
                delete.executeUpdate();
            }
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT INTO api_key_provider_credential (api_key_id, provider, credential_name) VALUES (?, ?, ?)")) {
                for (var entry : mapping.entrySet()) {
                    insert.setString(1, apiKeyId);
                    insert.setString(2, entry.getKey());
                    insert.setString(3, entry.getValue());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            return null;
        });
    }
}
