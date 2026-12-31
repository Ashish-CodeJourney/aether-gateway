package com.aether.gateway.proxy.config;

import com.aether.gateway.proxy.AetherGatewayApplication;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

@Testcontainers
class ShutdownWritesTheRequestLogIntegrationTest extends ShutdownWritesTheRequestLogContract {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:8")).withExposedPorts(6379);

    @BeforeEach
    void forgetTheRowsOfTheTestBefore() {
        if (database().sql("SELECT to_regclass('request_log') IS NOT NULL").query(Boolean.class).single()) {
            database().sql("TRUNCATE request_log").update();
        }
    }

    @Override
    protected ConfigurableApplicationContext start(List<String> settings) {
        return SpringApplication.run(AetherGatewayApplication.class, Stream.concat(settings.stream(), Stream.of(
                "--GATEWAY_DB_URL=" + POSTGRES.getJdbcUrl(),
                "--GATEWAY_DB_USER=" + POSTGRES.getUsername(),
                "--GATEWAY_DB_PASSWORD=" + POSTGRES.getPassword(),
                "--SPRING_DATA_REDIS_HOST=" + REDIS.getHost(),
                "--SPRING_DATA_REDIS_PORT=" + REDIS.getMappedPort(6379),
                "--AETHER_CACHE_SEMANTIC_ENABLED=false")).toArray(String[]::new));
    }

    @Override
    protected Map<String, Integer> rowsByEnd() {
        Map<String, Integer> counts = new HashMap<>();
        database().sql("SELECT trim(status || ' ' || coalesce(error_code, '')), count(*) FROM request_log GROUP BY 1").query((rows, n) -> counts.put(rows.getString(1), rows.getInt(2))).list();
        return counts;
    }

    @Override
    protected long tokensInRows() {
        return database().sql("SELECT sum(input_tokens + output_tokens) FROM request_log").query(Long.class).single();
    }

    @Override
    protected long tokensCharged(String keyId) throws Exception {
        String month = redis("--scan", "--pattern", "q:tokens:" + keyId + ":*");
        return Long.parseLong(redis("get", month));
    }

    private static JdbcClient database() {
        return JdbcClient.create(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    private static String redis(String... command) throws Exception {
        return REDIS.execInContainer(Stream.concat(Stream.of("redis-cli"), Stream.of(command)).toArray(String[]::new)).getStdout().strip();
    }
}
