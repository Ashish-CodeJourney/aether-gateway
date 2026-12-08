package com.aether.gateway.registry;

import com.aether.gateway.core.port.EvaluationStorePort;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.nio.file.Path;

class JdbcEvaluationStoreContractIntegrationTest extends EvaluationStoreContract {

    private static PostgreSQLContainer<?> postgres;
    private static JdbcClient jdbcClient;
    private static JdbcEvaluationStore store;

    @BeforeAll
    static void startPostgres() {
        postgres = new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("aether_evaluation_test")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();

        DataSource dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Path migrationsDir = Path.of("../../db/migrations").toAbsolutePath().normalize();
        Flyway.configure().dataSource(dataSource).locations("filesystem:" + migrationsDir).load().migrate();
        jdbcClient = JdbcClient.create(dataSource);
        store = new JdbcEvaluationStore(jdbcClient);
    }

    @AfterAll
    static void stopPostgres() {
        postgres.stop();
    }

    @BeforeEach
    void emptyTheStore() {
        jdbcClient.sql("DELETE FROM prompt_eval_run").update();
        jdbcClient.sql("DELETE FROM prompt_eval_suite").update();
    }

    @Override
    protected EvaluationStorePort store() {
        return store;
    }
}
