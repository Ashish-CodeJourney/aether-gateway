package com.aether.gateway.quota;

import com.aether.gateway.core.port.ProviderKeyMappingStorePort;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.List;

class JdbcProviderKeyMappingStoreIntegrationTest extends ProviderKeyMappingStoreContract {

    private static PostgreSQLContainer<?> postgres;
    private static JdbcProviderKeyMappingStore store;
    private static JdbcApiKeyAdminRepository keys;

    @BeforeAll
    static void startPostgres() {
        postgres = new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("aether_byok_test")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();

        DataSource dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Path migrationsDir = Path.of("../../db/migrations").toAbsolutePath().normalize();
        Flyway.configure().dataSource(dataSource).locations("filesystem:" + migrationsDir).load().migrate();
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        store = new JdbcProviderKeyMappingStore(jdbcClient, new JdbcTransactionManager(dataSource));
        keys = new JdbcApiKeyAdminRepository(jdbcClient);
    }

    @AfterAll
    static void stopPostgres() {
        postgres.stop();
    }

    @Override
    protected ProviderKeyMappingStorePort store() {
        return store;
    }

    @Override
    protected String existingKeyId() {
        return keys.create("byok", List.of(), null, null, null, null).summary().id();
    }
}
