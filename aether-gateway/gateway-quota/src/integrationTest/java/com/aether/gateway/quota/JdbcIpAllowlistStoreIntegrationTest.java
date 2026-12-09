package com.aether.gateway.quota;

import com.aether.gateway.core.port.IpAllowlistStorePort;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.List;

class JdbcIpAllowlistStoreIntegrationTest extends IpAllowlistStoreContract {

    private static PostgreSQLContainer<?> postgres;
    private static JdbcIpAllowlistStore store;
    private static JdbcApiKeyAdminRepository keys;

    @BeforeAll
    static void startPostgres() {
        postgres = new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("aether_ip_allowlist_test")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();

        DataSource dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Path migrationsDir = Path.of("../../db/migrations").toAbsolutePath().normalize();
        Flyway.configure().dataSource(dataSource).locations("filesystem:" + migrationsDir).load().migrate();
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        store = new JdbcIpAllowlistStore(jdbcClient, new org.springframework.jdbc.support.JdbcTransactionManager(dataSource));
        keys = new JdbcApiKeyAdminRepository(jdbcClient);
    }

    @AfterAll
    static void stopPostgres() {
        postgres.stop();
    }

    @Override
    protected IpAllowlistStorePort store() {
        return store;
    }

    @Override
    protected String existingKeyId() {
        return keys.create("ip-allowlist", List.of(), null, null, null, null).summary().id();
    }

    @org.junit.jupiter.api.Test
    void aConcurrentReaderNeverSeesTheListEmptyWhileItIsReplaced() throws Exception {
        String keyId = existingKeyId();
        var list = com.aether.gateway.core.domain.IpAllowlist.of(List.of("10.0.0.0/8", "192.168.0.0/16"));
        store.save(keyId, list);
        var sawEmpty = new java.util.concurrent.atomic.AtomicBoolean();
        var done = new java.util.concurrent.atomic.AtomicBoolean();
        Thread reader = Thread.ofVirtual().start(() -> {
            while (!done.get()) {
                if (store.find(keyId).entries().isEmpty()) {
                    sawEmpty.set(true);
                }
            }
        });

        for (int i = 0; i < 300; i++) {
            store.save(keyId, list);
        }
        done.set(true);
        reader.join();

        org.assertj.core.api.Assertions.assertThat(sawEmpty).isFalse();
    }
}
