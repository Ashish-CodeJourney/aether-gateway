package com.aether.gateway.live;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * .github/scripts/ollama-gateway-e2e.sh puts a lite gateway container in
 * front of a real Ollama, which needs Docker and Ollama and so only runs
 * in the nightly workflow. What can be checked in a normal build is its
 * contract with that workflow: how it is called, and that a run which
 * cannot even start still leaves a failed row for the summary and the
 * tracking issue.
 */
class OllamaGatewayScriptTest {

    private static final Path SCRIPT = Path.of("..", "..", ".github", "scripts", "ollama-gateway-e2e.sh");

    private record Run(int exitCode, String output) {
    }

    private static Run run(List<String> arguments, Map<String, String> environment) throws IOException, InterruptedException {
        var command = new java.util.ArrayList<>(List.of("bash", SCRIPT.toAbsolutePath().normalize().toString()));
        command.addAll(arguments);
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().putAll(environment);
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        return new Run(process.exitValue(), output);
    }

    private static int closedPort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    @Test
    void is_valid_bash() throws Exception {
        Process check = new ProcessBuilder("bash", "-n", SCRIPT.toAbsolutePath().normalize().toString()).redirectErrorStream(true).start();
        String output = new String(check.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertThat(check.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(check.exitValue()).as(output).isZero();
    }

    @Test
    void without_an_image_it_prints_its_usage_and_starts_nothing() throws Exception {
        Run run = run(List.of(), Map.of());

        assertThat(run.exitCode()).isEqualTo(2);
        assertThat(run.output()).contains("usage: ollama-gateway-e2e.sh <lite image> [gateway port]");
    }

    @Test
    void with_no_ollama_to_talk_to_it_fails_before_starting_a_gateway_and_reports_why(@TempDir Path directory) throws Exception {
        Path results = directory.resolve("nested").resolve("ollama-gateway.tsv");
        int port = closedPort();

        Run run = run(List.of("image-that-is-never-started"),
                Map.of("OLLAMA_PORT", String.valueOf(port), "AETHER_LIVE_GATEWAY_RESULTS_FILE", results.toString()));

        assertThat(run.exitCode()).isEqualTo(1);
        assertThat(run.output()).contains("FAIL: Ollama is not answering on http://localhost:" + port);
        assertThat(Files.readString(results))
                .isEqualTo("ollama-gateway\t*\tfail\tOllama is not answering on http://localhost:" + port + "\n");
    }
}
