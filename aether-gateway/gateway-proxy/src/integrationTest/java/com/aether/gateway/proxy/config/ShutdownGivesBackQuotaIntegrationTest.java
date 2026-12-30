package com.aether.gateway.proxy.config;

import com.aether.gateway.proxy.AetherGatewayApplication;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** The whole gateway on a real Redis and Postgres, stopped while requests wait for a provider that does not answer. */
@Testcontainers
@Timeout(300)
class ShutdownGivesBackQuotaIntegrationTest {

    private static final Duration DRAIN = Duration.ofSeconds(1);
    private static final Duration SHUTDOWN_WAIT = Duration.ofSeconds(3);
    private static final int REQUESTS_PER_ENDPOINT = 3;
    private static final String CHAT = "\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}],\"max_tokens\":50}";
    private static final List<List<String>> REQUESTS = List.of(
            List.of("/v1/chat/completions", "{\"model\":\"smart\"," + CHAT),
            List.of("/v1/chat/completions", "{\"model\":\"smart\",\"stream\":true," + CHAT),
            List.of("/v1/messages", "{\"model\":\"smart\"," + CHAT),
            List.of("/v1/messages", "{\"model\":\"smart\",\"stream\":true," + CHAT),
            List.of("/v1/responses", "{\"model\":\"smart\",\"input\":\"hi\"}"),
            List.of("/v1/responses", "{\"model\":\"smart\",\"stream\":true,\"input\":\"hi\"}"),
            List.of("/v1/embeddings", "{\"model\":\"smart\",\"input\":\"hi\"}"));

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:8")).withExposedPorts(6379);

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @TempDir
    private Path directory;

    @Test
    void requestsInFlightAtShutdownLeaveNothingReservedAndHoldItUpOnlyBriefly() throws Exception {
        int requests = REQUESTS.size() * REQUESTS_PER_ENDPOINT;
        CountDownLatch waiting = new CountDownLatch(requests);
        HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        provider.createContext("/", call -> {
            waiting.countDown();
            try {
                Thread.sleep(Duration.ofMinutes(5));
            } catch (InterruptedException stopped) {
                call.close();
            }
        });
        provider.start();
        ConfigurableApplicationContext gateway = startGateway(provider.getAddress().getPort());
        try {
            URI url = URI.create("http://127.0.0.1:" + ((WebServerApplicationContext) gateway).getWebServer().getPort());
            JsonNode key = admin("POST", url.resolve("/admin/api-keys"),
                    "{\"name\":\"k\",\"tags\":[],\"concurrency_limit\":100,\"monthly_token_budget\":1000000}");
            String keyId = key.path("summary").path("id").asString();
            admin("PUT", url.resolve("/admin/api-keys/" + keyId + "/customer-budgets"), "{\"default_monthly_usd\":1000,\"overrides\":{}}");
            IntStream.range(0, REQUESTS_PER_ENDPOINT).forEach(round -> REQUESTS.forEach(request -> http.sendAsync(
                    HttpRequest.newBuilder(url.resolve(request.getFirst()))
                            .header("Authorization", "Bearer " + key.path("raw_key").asString())
                            .header("Content-Type", "application/json")
                            .header("X-Aether-Customer-Id", "acme")
                            .POST(HttpRequest.BodyPublishers.ofString(request.getLast())).build(),
                    HttpResponse.BodyHandlers.ofString())));
            assertThat(waiting.await(60, TimeUnit.SECONDS)).as("every request has reached the provider").isTrue();
            assertThat(redis("--scan", "--pattern", "q:reserved:*").lines()).hasSize(requests);
            assertThat(customerHolds()).isEqualTo(requests);
            assertThat(slotsTaken(keyId)).isEqualTo(requests);

            long start = System.nanoTime();
            gateway.close();
            Duration took = Duration.ofNanos(System.nanoTime() - start);

            assertThat(redis("--scan", "--pattern", "q:reserved:*")).isEmpty();
            assertThat(slotsTaken(keyId)).isZero();
            assertThat(customerHolds()).isZero();
            String monthly = redis("--scan", "--pattern", "q:tokens:" + keyId + ":*");
            assertThat(redis("get", monthly)).isEqualTo("0");
            assertThat(took).as("the drain, the wait for the quota and a margin").isLessThan(DRAIN.plus(SHUTDOWN_WAIT).plusSeconds(4));
        } finally {
            gateway.close();
            provider.stop(0);
        }
    }

    private ConfigurableApplicationContext startGateway(int providerPort) throws IOException {
        Path routing = Files.writeString(directory.resolve("routing.yaml"), """
                providers:
                  only:
                    baseUrl: http://127.0.0.1:%d/v1
                    type: openai-compatible
                routes:
                  - alias: smart
                    chain:
                      - provider: only
                        model: m
                """.formatted(providerPort));
        return SpringApplication.run(AetherGatewayApplication.class,
                "--server.port=0",
                "--spring.lifecycle.timeout-per-shutdown-phase=" + DRAIN,
                "--aether.quota.shutdown-wait=" + SHUTDOWN_WAIT,
                "--GATEWAY_DB_URL=" + POSTGRES.getJdbcUrl(),
                "--GATEWAY_DB_USER=" + POSTGRES.getUsername(),
                "--GATEWAY_DB_PASSWORD=" + POSTGRES.getPassword(),
                "--SPRING_DATA_REDIS_HOST=" + REDIS.getHost(),
                "--SPRING_DATA_REDIS_PORT=" + REDIS.getMappedPort(6379),
                "--ROUTING_CONFIG_PATH=" + routing,
                "--COST_MODEL_CONFIG_PATH=../cost-model.yaml",
                "--AETHER_ADMIN_API_KEY=admin",
                "--AETHER_CACHE_SEMANTIC_ENABLED=false",
                "--AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS=127.0.0.1");
    }

    private JsonNode admin(String method, URI url, String body) throws Exception {
        HttpResponse<String> answer = http.send(HttpRequest.newBuilder(url)
                .header("X-Aether-Admin-Key", "admin").header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(answer.statusCode()).as(answer.body()).isBetween(200, 299);
        return JsonMapper.builder().build().readTree(answer.body().isBlank() ? "{}" : answer.body());
    }

    private static int slotsTaken(String keyId) throws Exception {
        return Integer.parseInt(redis("zcard", "q:slots:{q:conc:" + keyId + "}"));
    }

    private static int customerHolds() throws Exception {
        String holds = redis("--scan", "--pattern", "cb:{*}:*:reserved");
        return holds.isEmpty() ? 0 : Integer.parseInt(redis("hlen", holds));
    }

    private static String redis(String... command) throws Exception {
        return REDIS.execInContainer(Stream.concat(Stream.of("redis-cli"), Arrays.stream(command))
                .toArray(String[]::new)).getStdout().strip();
    }
}
