package com.aether.gateway.registry;

import com.aether.gateway.core.domain.credentials.EncryptedSecret;
import com.aether.gateway.core.domain.credentials.StoredProviderCredential;
import com.aether.gateway.core.port.ProviderCredentialStorePort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

public class JdbcProviderCredentialStore implements ProviderCredentialStorePort {

    private static final String SELECT = "SELECT name, key_id, nonce, ciphertext, created_at, updated_at FROM provider_credential";

    private final JdbcClient jdbcClient;

    public JdbcProviderCredentialStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public boolean create(StoredProviderCredential credential) {
        return jdbcClient.sql("""
                        INSERT INTO provider_credential (name, key_id, nonce, ciphertext, created_at, updated_at)
                        VALUES (:name, :keyId, :nonce, :ciphertext, :createdAt, :updatedAt)
                        ON CONFLICT (name) DO NOTHING
                        """)
                .param("name", credential.name())
                .param("keyId", credential.secret().keyId())
                .param("nonce", credential.secret().nonce())
                .param("ciphertext", credential.secret().ciphertext())
                .param("createdAt", Timestamp.from(credential.createdAt()))
                .param("updatedAt", Timestamp.from(credential.updatedAt()))
                .update() == 1;
    }

    @Override
    public boolean replace(StoredProviderCredential credential) {
        return jdbcClient.sql("""
                        UPDATE provider_credential SET key_id = :keyId, nonce = :nonce, ciphertext = :ciphertext, updated_at = :updatedAt
                        WHERE name = :name
                        """)
                .param("name", credential.name())
                .param("keyId", credential.secret().keyId())
                .param("nonce", credential.secret().nonce())
                .param("ciphertext", credential.secret().ciphertext())
                .param("updatedAt", Timestamp.from(credential.updatedAt()))
                .update() == 1;
    }

    @Override
    public Optional<StoredProviderCredential> find(String name) {
        return jdbcClient.sql(SELECT + " WHERE name = :name").param("name", name).query(JdbcProviderCredentialStore::toCredential).optional();
    }

    @Override
    public List<StoredProviderCredential> list() {
        return jdbcClient.sql(SELECT + " ORDER BY name").query(JdbcProviderCredentialStore::toCredential).list();
    }

    @Override
    public boolean delete(String name) {
        return jdbcClient.sql("DELETE FROM provider_credential WHERE name = :name").param("name", name).update() > 0;
    }

    private static StoredProviderCredential toCredential(ResultSet rs, int rowNum) throws SQLException {
        return new StoredProviderCredential(rs.getString("name"),
                new EncryptedSecret(rs.getString("key_id"), rs.getString("nonce"), rs.getString("ciphertext")),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }
}
