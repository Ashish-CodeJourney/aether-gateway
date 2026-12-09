package com.aether.gateway.quota;

import com.aether.gateway.core.port.ProviderKeyMappingStorePort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public class JdbcProviderKeyMappingStore implements ProviderKeyMappingStorePort {

    private final JdbcClient jdbcClient;
    private final TransactionTemplate transaction;

    public JdbcProviderKeyMappingStore(JdbcClient jdbcClient, PlatformTransactionManager transactionManager) {
        this.jdbcClient = jdbcClient;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public Map<String, String> find(String apiKeyId) {
        Map<String, String> mapping = new LinkedHashMap<>();
        jdbcClient.sql("""
                        SELECT provider, credential_name FROM api_key_provider_credential
                        WHERE api_key_id = :keyId
                        ORDER BY provider
                        """)
                .param("keyId", UUID.fromString(apiKeyId))
                .query((rs, row) -> mapping.put(rs.getString("provider"), rs.getString("credential_name")))
                .list();
        return Map.copyOf(mapping);
    }

    @Override
    public void save(String apiKeyId, Map<String, String> mapping) {
        UUID id = UUID.fromString(apiKeyId);
        transaction.executeWithoutResult(status -> {
            jdbcClient.sql("DELETE FROM api_key_provider_credential WHERE api_key_id = :keyId").param("keyId", id).update();
            mapping.forEach((provider, credential) -> jdbcClient.sql("""
                            INSERT INTO api_key_provider_credential (api_key_id, provider, credential_name)
                            VALUES (:keyId, :provider, :credential)
                            """)
                    .param("keyId", id)
                    .param("provider", provider)
                    .param("credential", credential)
                    .update());
        });
    }
}
