package com.aether.gateway.quota;

import com.aether.gateway.core.domain.IpAllowlist;
import com.aether.gateway.core.port.IpAllowlistStorePort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.stream.IntStream;

public class JdbcIpAllowlistStore implements IpAllowlistStorePort {

    private final JdbcClient jdbcClient;
    private final TransactionTemplate transaction;

    public JdbcIpAllowlistStore(JdbcClient jdbcClient, PlatformTransactionManager transactionManager) {
        this.jdbcClient = jdbcClient;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public IpAllowlist find(String keyId) {
        return IpAllowlist.of(jdbcClient.sql("""
                        SELECT entry FROM api_key_ip_allowlist
                        WHERE api_key_id = :keyId
                        ORDER BY position
                        """)
                .param("keyId", UUID.fromString(keyId))
                .query(String.class)
                .list());
    }

    @Override
    public void save(String keyId, IpAllowlist allowlist) {
        UUID id = UUID.fromString(keyId);
        transaction.executeWithoutResult(status -> replace(id, allowlist));
    }

    private void replace(UUID id, IpAllowlist allowlist) {
        jdbcClient.sql("DELETE FROM api_key_ip_allowlist WHERE api_key_id = :keyId").param("keyId", id).update();
        IntStream.range(0, allowlist.entries().size()).forEach(position -> jdbcClient.sql("""
                        INSERT INTO api_key_ip_allowlist (api_key_id, position, entry)
                        VALUES (:keyId, :position, :entry)
                        """)
                .param("keyId", id)
                .param("position", position)
                .param("entry", allowlist.entries().get(position))
                .update());
    }
}
