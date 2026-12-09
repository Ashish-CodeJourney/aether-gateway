package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.IpAllowlist;
import com.aether.gateway.core.port.IpAllowlistStorePort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

public class SqliteIpAllowlistStore implements IpAllowlistStorePort {

    private final SqliteDatabase database;

    public SqliteIpAllowlistStore(SqliteDatabase database) {
        this.database = database;
    }

    @Override
    public IpAllowlist find(String keyId) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT entry FROM api_key_ip_allowlist WHERE api_key_id = ? ORDER BY position")) {
                select.setString(1, keyId);
                try (ResultSet rs = select.executeQuery()) {
                    List<String> entries = new ArrayList<>();
                    while (rs.next()) {
                        entries.add(rs.getString("entry"));
                    }
                    return IpAllowlist.of(entries);
                }
            }
        });
    }

    @Override
    public void save(String keyId, IpAllowlist allowlist) {
        database.write(c -> {
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM api_key_ip_allowlist WHERE api_key_id = ?")) {
                delete.setString(1, keyId);
                delete.executeUpdate();
            }
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT INTO api_key_ip_allowlist (api_key_id, position, entry) VALUES (?, ?, ?)")) {
                for (int position = 0; position < allowlist.entries().size(); position++) {
                    insert.setString(1, keyId);
                    insert.setInt(2, position);
                    insert.setString(3, allowlist.entries().get(position));
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            return null;
        });
    }
}
