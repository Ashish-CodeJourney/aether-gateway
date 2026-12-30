package com.aether.gateway.proxy.config;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A gateway that is stopped with rows in its queue and requests that wait
 * for a provider: each request it answered and each it cut has its row.
 */
@Timeout(300)
abstract class ShutdownWritesTheRequestLogContract {

    protected static final Duration DRAIN = Duration.ofSeconds(1);
    protected static final Duration QUOTA_WAIT = Duration.ofSeconds(3);
    protected static final Duration LOG_WAIT = Duration.ofSeconds(5);
    private static final int ANSWERED = 300;
    private static final int CUT_PER_ENDPOINT = 5;
    private static final int TOKENS_PER_ANSWER = 12;
    private static final String CHAT = "\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}],\"max_tokens\":50}";
    private static final List<List<String>> SLOW_REQUESTS = List.of(
            List.of("/v1/chat/completions", "{\"model\":\"slow\"," + CHAT),
            List.of("/v1/chat/completions", "{\"model\":\"slow\",\"stream\":true," + CHAT),
            List.of("/v1/messages", "{\"model\":\"slow\"," + CHAT),
            List.of("/v1/messages", "{\"model\":\"slow\",\"stream\":true," + CHAT),
            List.of("/v1/responses", "{\"model\":\"slow\",\"input\":\"hi\"}"),
            List.of("/v1/responses", "{\"model\":\"slow\",\"stream\":true,\"input\":\"hi\"}"),
            List.of("/v1/embeddings", "{\"model\":\"slow\",\"input\":\"hi\"}"));

    @TempDir
    private Path directory;

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    /** @param settings what the test sets, as command line arguments */
    protected abstract ConfigurableApplicationContext start(List<String> settings);

    /** Rows of the log by status, read when the gateway has stopped. */
    protected abstract Map<String, Integer> rowsByStatus() throws Exception;

    /** Input and output tokens of all rows. */
    protected abstract long tokensInRows() throws Exception;

    /** What the key's month was charged, read when the gateway has stopped. */
    protected abstract long tokensCharged(String keyId) throws Exception;

    @Test
    void everyAnsweredAndEveryCutRequestHasItsRow() throws Exception {
        int cut = SLOW_REQUESTS.size() * CUT_PER_ENDPOINT;
        CountDownLatch waiting = new CountDownLatch(cut);
        HttpServer provider = provider(waiting);
        ConfigurableApplicationContext gateway = start(settings(provider.getAddress().getPort()));
        try {
            URI url = URI.create("http://127.0.0.1:" + ((WebServerApplicationContext) gateway).getWebServer().getPort());
            HttpResponse<String> created = http.send(HttpRequest.newBuilder(url.resolve("/admin/api-keys"))
                    .header("X-Aether-Admin-Key", "admin").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"k\",\"tags\":[],\"concurrency_limit\":1000,\"monthly_token_budget\":10000000}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
            var key = JsonMapper.builder().build().readTree(created.body());
            String rawKey = key.path("raw_key").asString();
            List<CompletableFuture<HttpResponse<String>>> answers = IntStream.range(0, ANSWERED)
                    .mapToObj(i -> send(url, rawKey, List.of("/v1/chat/completions", "{\"model\":\"quick\"," + CHAT))).toList();
            assertThat(answers).allSatisfy(answer -> assertThat(answer.get(60, TimeUnit.SECONDS).statusCode()).isEqualTo(200));
            IntStream.range(0, CUT_PER_ENDPOINT).forEach(round -> SLOW_REQUESTS.forEach(request -> send(url, rawKey, request)));
            assertThat(waiting.await(60, TimeUnit.SECONDS)).as("every request has reached the provider").isTrue();
            assertThat(rowsByStatus()).as("the rows are still queued").isEmpty();

            long start = System.nanoTime();
            gateway.close();
            Duration took = Duration.ofNanos(System.nanoTime() - start);

            assertThat(rowsByStatus()).isEqualTo(Map.of("OK", ANSWERED, "CANCELLED", cut));
            assertThat(tokensInRows()).isEqualTo((long) ANSWERED * TOKENS_PER_ANSWER);
            assertThat(tokensCharged(key.path("summary").path("id").asString())).isEqualTo(tokensInRows());
            assertThat(took).isLessThan(DRAIN.plus(QUOTA_WAIT).plus(LOG_WAIT).plusSeconds(4));
        } finally {
            gateway.close();
            provider.stop(0);
        }
    }

    private CompletableFuture<HttpResponse<String>> send(URI url, String rawKey, List<String> request) {
        return http.sendAsync(HttpRequest.newBuilder(url.resolve(request.getFirst()))
                .header("Authorization", "Bearer " + rawKey)
                .header("Content-Type", "application/json")
                .header("X-Aether-No-Cache", "true")
                .POST(HttpRequest.BodyPublishers.ofString(request.getLast())).build(), HttpResponse.BodyHandlers.ofString());
    }

    private List<String> settings(int providerPort) throws IOException {
        Path routing = Files.writeString(directory.resolve("routing.yaml"), """
                providers:
                  only:
                    baseUrl: http://127.0.0.1:%d/v1
                    type: openai-compatible
                routes:
                  - alias: slow
                    chain:
                      - provider: only
                        model: slow
                  - alias: quick
                    chain:
                      - provider: only
                        model: quick
                """.formatted(providerPort));
        return List.of(
                "--server.port=0",
                "--spring.lifecycle.timeout-per-shutdown-phase=" + DRAIN,
                "--aether.quota.shutdown-wait=" + QUOTA_WAIT,
                "--aether.request-log.shutdown-wait=" + LOG_WAIT,
                "--aether.request-log.flush-interval=1m",
                "--aether.request-log.batch-size=2000",
                "--aether.routing.bulkhead.max-concurrent-calls=1000",
                "--ROUTING_CONFIG_PATH=" + routing,
                "--COST_MODEL_CONFIG_PATH=../cost-model.yaml",
                "--AETHER_ADMIN_API_KEY=admin",
                "--AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS=127.0.0.1");
    }

    private static HttpServer provider(CountDownLatch waiting) throws IOException {
        HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        provider.createContext("/", call -> {
            if (new String(call.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).contains("\"quick\"")) {
                answer(call);
                return;
            }
            waiting.countDown();
            try {
                Thread.sleep(Duration.ofMinutes(5));
            } catch (InterruptedException stopped) {
                call.close();
            }
        });
        provider.start();
        return provider;
    }

    private static void answer(HttpExchange call) throws IOException {
        byte[] body = """
                {"id":"1","object":"chat.completion","created":1,"model":"quick",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"hello"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":7,"completion_tokens":5,"total_tokens":12}}""".getBytes(StandardCharsets.UTF_8);
        call.getResponseHeaders().add("Content-Type", "application/json");
        call.sendResponseHeaders(200, body.length);
        call.getResponseBody().write(body);
        call.close();
    }
}
