package com.aether.gateway.registry.sqlite;

import com.aether.gateway.core.domain.credentials.EncryptedSecret;
import com.aether.gateway.core.domain.credentials.StoredProviderCredential;
import com.aether.gateway.core.port.ProviderCredentialStorePort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class SqliteProviderCredentialStore implements ProviderCredentialStorePort {

    private static final String SELECT = "SELECT name, key_id, nonce, ciphertext, created_at, updated_at FROM provider_credential";

    private final SqliteDatabase database;

    public SqliteProviderCredentialStore(SqliteDatabase database) {
        this.database = database;
    }

    @Override
    public boolean create(StoredProviderCredential credential) {
        return database.write(c -> {
            try (PreparedStatement insert = c.prepareStatement("""
                    INSERT INTO provider_credential (name, key_id, nonce, ciphertext, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT (name) DO NOTHING
                    """)) {
                insert.setString(1, credential.name());
                insert.setString(2, credential.secret().keyId());
                insert.setString(3, credential.secret().nonce());
                insert.setString(4, credential.secret().ciphertext());
                insert.setString(5, credential.createdAt().toString());
                insert.setString(6, credential.updatedAt().toString());
                return insert.executeUpdate() == 1;
            }
        });
    }

    @Override
    public boolean replace(StoredProviderCredential credential) {
        return database.write(c -> {
            try (PreparedStatement update = c.prepareStatement("""
                    UPDATE provider_credential SET key_id = ?, nonce = ?, ciphertext = ?, updated_at = ? WHERE name = ?
                    """)) {
                update.setString(1, credential.secret().keyId());
                update.setString(2, credential.secret().nonce());
                update.setString(3, credential.secret().ciphertext());
                update.setString(4, credential.updatedAt().toString());
                update.setString(5, credential.name());
                return update.executeUpdate() == 1;
            }
        });
    }

    @Override
    public Optional<StoredProviderCredential> find(String name) {
        return database.read(c -> query(c, SELECT + " WHERE name = ?", name).stream().findFirst());
    }

    @Override
    public List<StoredProviderCredential> list() {
        return database.read(c -> query(c, SELECT + " ORDER BY name", null));
    }

    @Override
    public boolean delete(String name) {
        return database.write(c -> {
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM provider_credential WHERE name = ?")) {
                delete.setString(1, name);
                return delete.executeUpdate() > 0;
            }
        });
    }

    private static List<StoredProviderCredential> query(Connection c, String sql, String parameter) throws SQLException {
        try (PreparedStatement select = c.prepareStatement(sql)) {
            if (parameter != null) {
                select.setString(1, parameter);
            }
            List<StoredProviderCredential> rows = new ArrayList<>();
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    rows.add(new StoredProviderCredential(rs.getString(1),
                            new EncryptedSecret(rs.getString(2), rs.getString(3), rs.getString(4)),
                            Instant.parse(rs.getString(5)), Instant.parse(rs.getString(6))));
                }
            }
            return List.copyOf(rows);
        }
    }
}
