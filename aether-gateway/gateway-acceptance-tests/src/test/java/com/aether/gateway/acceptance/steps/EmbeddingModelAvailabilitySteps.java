package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #217, ADR-040: a second gateway process whose embedding model
 * directory is empty, the stand-in for a model that cannot be fetched.
 * It shares the suite's Postgres, Redis and routing policy; requests use
 * their own API key, so nothing it caches is seen by other scenarios.
 */
public class EmbeddingModelAvailabilitySteps {

    private static final String ROUTE = "mock-lenient-cache";
    private static final Duration MODEL_ARRIVAL_WAIT = Duration.ofSeconds(60);

    private final GatewayClient client = new GatewayClient();

    private AcceptanceEnvironment.ExtraGateway gateway;
    private Path modelDirectory;
    private String apiKey;
    private HttpResponse<String> lastResponse;

    @After
    public void stopTheSecondGateway() {
        if (gateway != null) {
            gateway.stop();
        }
    }

    @Given("a second gateway is started with an empty embedding model directory")
    public void aSecondGatewayIsStartedWithAnEmptyEmbeddingModelDirectory() throws Exception {
        gateway = startWithoutTheModel(Map.of("AETHER_CACHE_SEMANTIC_RETRY_BACKOFF", "PT1S"));
        gateway.awaitHealthy();
        apiKey = AcceptanceEnvironment.createApiKey(null, null, null);
    }

    @When("a second gateway that requires the semantic cache is started with an empty embedding model directory")
    public void aSecondGatewayThatRequiresTheSemanticCacheIsStarted() throws Exception {
        gateway = startWithoutTheModel(Map.of("AETHER_CACHE_SEMANTIC_REQUIRED", "true"));
    }

    private AcceptanceEnvironment.ExtraGateway startWithoutTheModel(Map<String, String> settings) throws Exception {
        modelDirectory = Files.createTempDirectory("aether-no-embedding-model-");
        modelDirectory.toFile().deleteOnExit();
        Map<String, String> overrides = new HashMap<>(settings);
        overrides.put("AETHER_CACHE_EMBEDDING_MODEL_DIR", modelDirectory.toString());
        return AcceptanceEnvironment.startExtraGateway(overrides);
    }

    @Then("the second gateway is ready")
    public void theSecondGatewayIsReady() throws Exception {
        HttpResponse<String> readiness = client.get(gateway.baseUrl() + "/actuator/health/readiness");
        assertThat(readiness.statusCode()).as("readiness: %s", readiness.body()).isEqualTo(200);
        assertThat(readiness.body()).contains("\"status\":\"UP\"");
    }

    @Then("the second gateway reports its semantic cache as {string}")
    public void theSecondGatewayReportsItsSemanticCacheAs(String state) throws Exception {
        String expected = "\"state\":\"" + state + "\"";
        long deadline = System.nanoTime() + MODEL_ARRIVAL_WAIT.toNanos();
        HttpResponse<String> health = semanticCacheHealth();
        while (!health.body().contains(expected) && System.nanoTime() < deadline) {
            Thread.sleep(250);
            health = semanticCacheHealth();
        }
        assertThat(health.statusCode()).as("health: %s", health.body()).isEqualTo(200);
        assertThat(health.body())
                .as("a missing model never fails the health check")
                .contains(expected)
                .contains("\"status\":\"UP\"");
    }

    private HttpResponse<String> semanticCacheHealth() throws Exception {
        return client.get(gateway.baseUrl() + "/actuator/health/semantic-cache");
    }

    @Then("the second gateway's metrics report the semantic cache as {string}")
    public void theSecondGatewaysMetricsReportTheSemanticCacheAs(String state) throws Exception {
        HttpResponse<String> metrics = client.get(gateway.baseUrl() + "/actuator/prometheus");
        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(currentStates(metrics.body())).containsExactly(state);
    }

    private List<String> currentStates(String prometheusText) {
        Pattern current = Pattern.compile(
                "^aether_gateway_semantic_cache_state\\{[^}]*state=\"([a-z]+)\"[^}]*} 1(\\.0)?$", Pattern.MULTILINE);
        return current.matcher(prometheusText).results().map(match -> match.group(1)).toList();
    }

    @When("a client asks the second gateway {string}")
    public void aClientAsksTheSecondGateway(String prompt) throws Exception {
        String body = "{\"model\": \"" + ROUTE + "\", \"messages\": [{\"role\": \"user\", \"content\": \""
                + prompt.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}]}";
        lastResponse = client.postJson(gateway.baseUrl() + "/v1/chat/completions", body, apiKey, null);
        assertThat(lastResponse.statusCode()).as("body: %s", lastResponse.body()).isEqualTo(200);
    }

    @Then("the second gateway answers with cache status {string}")
    public void theSecondGatewayAnswersWithCacheStatus(String status) {
        assertThat(lastResponse.headers().firstValue("X-Aether-Cache"))
                .as("response headers: %s", lastResponse.headers().map())
                .hasValue(status);
    }

    @When("the embedding model files are put in that directory")
    public void theEmbeddingModelFilesArePutInThatDirectory() throws IOException {
        for (String name : List.of("tokenizer.json", "model.onnx")) {
            Path arriving = modelDirectory.resolve(name + ".arriving");
            Files.copy(downloaded(name), arriving);
            Files.move(arriving, modelDirectory.resolve(name), StandardCopyOption.ATOMIC_MOVE);
        }
    }

    /** The copy the suite's own gateway downloaded or was given, wherever in its directory it is kept. */
    private Path downloaded(String name) throws IOException {
        Path cache = AcceptanceEnvironment.embeddingModelCacheDirectory();
        try (Stream<Path> files = Files.walk(cache)) {
            return files.filter(file -> file.getFileName().toString().equals(name))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No " + name + " under " + cache));
        }
    }

    @Then("the second gateway exits without serving a request")
    public void theSecondGatewayExitsWithoutServingARequest() throws Exception {
        assertThat(gateway.process().waitFor(60, TimeUnit.SECONDS))
                .as("a gateway that requires the semantic cache must stop when the model is missing")
                .isTrue();
        assertThat(gateway.process().exitValue()).isNotZero();
    }
}
