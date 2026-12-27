package com.aether.gateway.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.transformers.ResourceCacheService;

class RetryingModelResourceTest {

    private static final byte[] MODEL = "model-bytes".getBytes(StandardCharsets.UTF_8);
    private static final RetryingModelResource.RetryPolicy FAST = new RetryingModelResource.RetryPolicy(
            3, Duration.ofMillis(1), Duration.ofSeconds(2), Duration.ofMillis(300));

    private final List<HttpServer> servers = new ArrayList<>();
    private final AtomicInteger requests = new AtomicInteger();

    /** A status of 0 stalls past the read timeout; -1 sends fewer bytes than it declares. */
    private String serve(int... statuses) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            int status = statuses[Math.min(requests.getAndIncrement(), statuses.length - 1)];
            try (exchange) {
                if (status == 0) {
                    Thread.sleep(1_000);
                    exchange.sendResponseHeaders(200, MODEL.length);
                    exchange.getResponseBody().write(MODEL);
                } else if (status == -1) {
                    exchange.sendResponseHeaders(200, MODEL.length);
                    exchange.getResponseBody().write(MODEL, 0, 4);
                    exchange.getResponseBody().flush();
                } else {
                    exchange.sendResponseHeaders(status, status == 200 ? MODEL.length : -1);
                    if (status == 200) {
                        exchange.getResponseBody().write(MODEL);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        servers.add(server);
        return "http://localhost:" + server.getAddress().getPort() + "/onnx/model.onnx";
    }

    @AfterEach
    void stopServers() {
        servers.forEach(server -> server.stop(0));
    }

    private static byte[] read(String url) throws IOException {
        try (InputStream stream = new RetryingModelResource(url, FAST).getInputStream()) {
            return stream.readAllBytes();
        }
    }

    @Test
    void retriesServerErrorsAndRateLimitsUntilTheDownloadSucceeds() throws IOException {
        assertThat(read(serve(503, 429, 200))).isEqualTo(MODEL);
        assertThat(requests).hasValue(3);
    }

    @Test
    void givesUpAfterTheLastAttemptNamingTheUrl() throws IOException {
        String url = serve(502);

        assertThatThrownBy(() -> read(url))
                .isInstanceOf(IOException.class)
                .hasMessage("Could not download " + url + " after 3 attempts: HTTP 502");
        assertThat(requests).hasValue(3);
    }

    @Test
    void failsAtOnceOnAClientError() throws IOException {
        String url = serve(404, 200);

        assertThatThrownBy(() -> read(url))
                .isInstanceOf(IOException.class)
                .hasMessage("Could not download " + url + ": HTTP 404 (not retried)");
        assertThat(requests).hasValue(1);
    }

    @Test
    void retriesAResponseThatStalls() throws IOException {
        assertThat(read(serve(0, 200))).isEqualTo(MODEL);
        assertThat(requests).hasValue(2);
    }

    @Test
    void retriesAResponseThatEndsEarly() throws IOException {
        assertThat(read(serve(-1, 200))).isEqualTo(MODEL);
        assertThat(requests).hasValue(2);
    }

    @Test
    void reportsAHostThatRefusesConnections() throws IOException {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        String url = "http://localhost:" + port + "/model.onnx";

        assertThatThrownBy(() -> read(url))
                .isInstanceOf(IOException.class)
                .hasMessageStartingWith("Could not download " + url + " after 3 attempts: ");
    }

    @Test
    void aCachedFileNeedsNoNetwork(@TempDir Path cacheDirectory) throws IOException {
        String url = serve(200);
        ResourceCacheService cache = new ResourceCacheService(cacheDirectory.toString());
        cache.getCachedResource(new RetryingModelResource(url, FAST));
        stopServers();

        byte[] cached = cache.getCachedResource(new RetryingModelResource(url, FAST)).getContentAsByteArray();

        assertThat(cached).isEqualTo(MODEL);
        assertThat(requests).hasValue(1);
    }

    @Test
    void aBodyLongerThanExpectedIsAbandonedAndNotRetried() throws IOException {
        String url = serve(200);

        assertThatThrownBy(() -> new RetryingModelResource(url, FAST, MODEL.length - 1).getInputStream())
                .isInstanceOf(RetryingModelResource.TooLargeException.class)
                .hasMessageContaining(url);
        assertThat(requests).hasValue(1);
    }

    @Test
    void aBodyOfExactlyTheExpectedSizeIsDownloaded() throws IOException {
        String url = serve(200);

        try (InputStream stream = new RetryingModelResource(url, FAST, MODEL.length).getInputStream()) {
            assertThat(stream.readAllBytes()).isEqualTo(MODEL);
        }
    }
}
