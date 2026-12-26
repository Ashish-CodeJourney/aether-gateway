package com.aether.gateway.live;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * The repository's mock-provider, started from its built boot jar as a
 * separate OS process on a free port, so the adapters reach it over HTTP
 * exactly as they reach a real provider.
 */
final class MockProviderProcess implements AutoCloseable {

    private static final String JAR_PROPERTY = "mock.provider.jar";
    private static final Duration STARTUP_TIMEOUT = Duration.ofSeconds(90);

    private final Process process;
    private final int port;

    private MockProviderProcess(Process process, int port) {
        this.process = process;
        this.port = port;
    }

    static MockProviderProcess start() throws IOException, InterruptedException {
        String jar = System.getProperty(JAR_PROPERTY);
        if (jar == null) {
            throw new IllegalStateException("System property " + JAR_PROPERTY + " is not set; run through Gradle "
                    + "(:gateway-live-tests:test or :gateway-live-tests:liveTest), which builds and wires the jar");
        }
        int port = freePort();
        ProcessBuilder builder = new ProcessBuilder(javaExecutable(), "-jar", jar);
        builder.environment().put("MOCK_PROVIDER_PORT", String.valueOf(port));
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        var started = new MockProviderProcess(builder.start(), port);
        try {
            started.awaitHealthy();
            return started;
        } catch (IOException | InterruptedException | RuntimeException e) {
            started.close();
            throw e;
        }
    }

    String baseUrl() {
        return "http://localhost:" + port;
    }

    @Override
    public void close() {
        process.destroy();
    }

    private void awaitHealthy() throws IOException, InterruptedException {
        HttpRequest health = HttpRequest.newBuilder(URI.create(baseUrl() + "/healthz")).timeout(Duration.ofSeconds(2)).GET().build();
        long deadline = System.nanoTime() + STARTUP_TIMEOUT.toNanos();
        try (HttpClient client = HttpClient.newHttpClient()) {
            while (System.nanoTime() < deadline) {
                if (!process.isAlive()) {
                    throw new IllegalStateException("mock-provider exited with code " + process.exitValue() + " before becoming healthy");
                }
                if (answers(client, health)) {
                    return;
                }
                Thread.sleep(250);
            }
        }
        throw new IllegalStateException("mock-provider at " + baseUrl() + " did not become healthy within " + STARTUP_TIMEOUT.toSeconds() + " seconds");
    }

    private static boolean answers(HttpClient client, HttpRequest health) throws InterruptedException {
        try {
            return client.send(health, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
        } catch (IOException notUpYet) {
            return false;
        }
    }

    private static String javaExecutable() {
        return ProcessHandle.current().info().command().orElse("java");
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
