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
import java.io.UncheckedIOException;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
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

    private static final List<List<String>> BROKEN_OFF_STREAMS = List.of(
            List.of("/v1/chat/completions", "{\"model\":\"breaks-off\",\"stream\":true," + CHAT),
            List.of("/v1/messages", "{\"model\":\"breaks-off\",\"stream\":true," + CHAT),
            List.of("/v1/responses", "{\"model\":\"breaks-off\",\"stream\":true,\"input\":\"hi\"}"));

    private static final List<String> QUICK = List.of("/v1/chat/completions", "{\"model\":\"quick\"," + CHAT);

    @TempDir
    private Path directory;

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    /** @param settings what the test sets, as command line arguments */
    protected abstract ConfigurableApplicationContext start(List<String> settings);

    /** Rows of the log by status and error code, as in {@code CANCELLED gateway_shutdown}, read when the gateway has stopped. */
    protected abstract Map<String, Integer> rowsByEnd() throws Exception;

    /** Input and output tokens of all rows. */
    protected abstract long tokensInRows() throws Exception;

    /** What the key's month was charged, read when the gateway has stopped. */
    protected abstract long tokensCharged(String keyId) throws Exception;

    /** A test context that is paused, or a checkpoint that is restored. */
    @Test
    void aGatewayThatIsStoppedAndStartedAgainAnswersAndLogsAgain() throws Exception {
        Provider provider = new Provider();
        ConfigurableApplicationContext gateway = start(settings(provider.port()));
        try {
            assertThat(send(urlOf(gateway), createKey(urlOf(gateway)).rawKey(), QUICK).get(60, TimeUnit.SECONDS).statusCode()).isEqualTo(200);

            gateway.stop();
            gateway.start();

            URI url = urlOf(gateway);
            HttpResponse<String> readiness = http.send(
                    HttpRequest.newBuilder(url.resolve("/actuator/health/readiness")).timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(readiness.body()).contains("\"UP\"");
            HttpResponse<String> answer = send(url, createKey(url).rawKey(), QUICK).get(60, TimeUnit.SECONDS);
            assertThat(answer.statusCode()).isEqualTo(200);
            assertThat(answer.body()).contains("hello");
            gateway.close();
            assertThat(rowsByEnd()).isEqualTo(Map.of("OK", 2));
        } finally {
            gateway.close();
            provider.close();
        }
    }

    @Test
    void everyAnsweredAndEveryCutRequestHasItsRow() throws Exception {
        int cut = SLOW_REQUESTS.size() * CUT_PER_ENDPOINT;
        int brokenOff = BROKEN_OFF_STREAMS.size() * CUT_PER_ENDPOINT;
        Provider provider = new Provider();
        ConfigurableApplicationContext gateway = start(settings(provider.port()));
        try {
            URI url = urlOf(gateway);
            Key key = createKey(url);
            List<CompletableFuture<HttpResponse<String>>> answers = IntStream.range(0, ANSWERED).mapToObj(i -> send(url, key.rawKey(), QUICK)).toList();
            assertThat(answers).allSatisfy(answer -> assertThat(answer.get(60, TimeUnit.SECONDS).statusCode()).isEqualTo(200));
            IntStream.range(0, CUT_PER_ENDPOINT).forEach(round -> SLOW_REQUESTS.forEach(request -> send(url, key.rawKey(), request)));
            List<CompletableFuture<Integer>> begun = IntStream.range(0, CUT_PER_ENDPOINT).boxed()
                    .flatMap(round -> BROKEN_OFF_STREAMS.stream()).map(request -> firstByteOf(url, key.rawKey(), request)).toList();
            assertThat(begun).allSatisfy(stream -> assertThat(stream.get(60, TimeUnit.SECONDS)).isPositive());
            assertThat(provider.waitingFor(cut)).as("every request has reached the provider").isTrue();
            assertThat(rowsByEnd()).as("the rows are still queued").isEmpty();

            long start = System.nanoTime();
            gateway.close();
            Duration took = Duration.ofNanos(System.nanoTime() - start);

            assertThat(rowsByEnd()).isEqualTo(Map.of("OK", ANSWERED, "CANCELLED gateway_shutdown", cut + brokenOff));
            assertThat(tokensInRows()).as("a stream that had begun is charged its estimate").isGreaterThan((long) ANSWERED * TOKENS_PER_ANSWER);
            assertThat(tokensCharged(key.id())).isEqualTo(tokensInRows());
            assertThat(took).isLessThan(DRAIN.plus(QUOTA_WAIT).plus(LOG_WAIT).plusSeconds(4));
        } finally {
            gateway.close();
            provider.close();
        }
    }

    private record Key(String id, String rawKey) {
    }

    private Key createKey(URI url) throws Exception {
        HttpResponse<String> created = http.send(HttpRequest.newBuilder(url.resolve("/admin/api-keys"))
                .header("X-Aether-Admin-Key", "admin").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"k\",\"tags\":[],\"concurrency_limit\":1000,\"monthly_token_budget\":10000000}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        var key = JsonMapper.builder().build().readTree(created.body());
        return new Key(key.path("summary").path("id").asString(), key.path("raw_key").asString());
    }

    private static URI urlOf(ConfigurableApplicationContext gateway) {
        return URI.create("http://127.0.0.1:" + ((WebServerApplicationContext) gateway).getWebServer().getPort());
    }

    private CompletableFuture<Integer> firstByteOf(URI url, String rawKey, List<String> request) {
        return http.sendAsync(post(url, rawKey, request), HttpResponse.BodyHandlers.ofInputStream()).thenApply(answer -> {
            try {
                return answer.body().read();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private CompletableFuture<HttpResponse<String>> send(URI url, String rawKey, List<String> request) {
        return http.sendAsync(post(url, rawKey, request), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest post(URI url, String rawKey, List<String> request) {
        return HttpRequest.newBuilder(url.resolve(request.getFirst()))
                .header("Authorization", "Bearer " + rawKey)
                .header("Content-Type", "application/json")
                .header("X-Aether-No-Cache", "true")
                .POST(HttpRequest.BodyPublishers.ofString(request.getLast())).build();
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
                  - alias: breaks-off
                    chain:
                      - provider: only
                        model: breaks-off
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

    /** Answers for the model {@code quick}, begins to for {@code breaks-off}, and otherwise lets its caller wait. */
    private static final class Provider implements AutoCloseable {
        private final ExecutorService calls = Executors.newVirtualThreadPerTaskExecutor();
        private final Semaphore waiting = new Semaphore(0);
        private final CountDownLatch closed = new CountDownLatch(1);
        private final HttpServer server;

        private Provider() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(calls);
            server.createContext("/", this::answer);
            server.start();
        }

        private int port() {
            return server.getAddress().getPort();
        }

        private boolean waitingFor(int callers) throws InterruptedException {
            return waiting.tryAcquire(callers, 60, TimeUnit.SECONDS);
        }

        private void answer(HttpExchange call) throws IOException {
            String request = new String(call.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (request.contains("\"quick\"")) {
                byte[] body = """
                        {"id":"1","object":"chat.completion","created":1,"model":"quick",
                         "choices":[{"index":0,"message":{"role":"assistant","content":"hello"},"finish_reason":"stop"}],
                         "usage":{"prompt_tokens":7,"completion_tokens":5,"total_tokens":12}}""".getBytes(StandardCharsets.UTF_8);
                call.getResponseHeaders().add("Content-Type", "application/json");
                call.sendResponseHeaders(200, body.length);
                call.getResponseBody().write(body);
                call.close();
                return;
            }
            if (request.contains("\"breaks-off\"")) {
                call.getResponseHeaders().add("Content-Type", "text/event-stream");
                call.sendResponseHeaders(200, 0);
                call.getResponseBody().write(("data: {\"id\":\"1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"breaks-off\","
                        + "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"hel\"}}]}\n\n").getBytes(StandardCharsets.UTF_8));
                call.getResponseBody().flush();
            } else {
                waiting.release();
            }
            try {
                closed.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void close() {
            closed.countDown();
            server.stop(0);
            calls.shutdownNow();
        }
    }
}
