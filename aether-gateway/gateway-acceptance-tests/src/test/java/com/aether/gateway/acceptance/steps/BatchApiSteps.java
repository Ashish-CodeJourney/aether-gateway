package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

public class BatchApiSteps {

    private static final Duration USAGE_WAIT = Duration.ofSeconds(15);

    private final GatewayClient client = new GatewayClient();
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    private AcceptanceEnvironment.CreatedKey key;
    private String fileId;
    private String batchId;
    private JsonNode batch;
    private HttpResponse<String> lastResponse;

    @Given("an API key for batch work")
    public void anApiKeyForBatchWork() {
        key = AcceptanceEnvironment.createApiKeyWithId(null, null, 1_000_000L);
    }

    @When("that key uploads a batch input file of {int} chat requests for model {string}")
    public void thatKeyUploadsABatchInputFile(int count, String model) throws Exception {
        String jsonl = IntStream.range(0, count)
                .mapToObj(i -> """
                        {"custom_id":"req-%d","method":"POST","url":"/v1/chat/completions","body":{"model":"%s","messages":[{"role":"user","content":"batch %d"}]}}
                        """.formatted(i, model, i))
                .reduce("", String::concat);
        HttpResponse<String> response = uploadFile(jsonl);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        fileId = json.readTree(response.body()).get("id").asString();
    }

    @When("that key creates a batch from the uploaded file")
    public void thatKeyCreatesABatch() throws Exception {
        String body = """
                {"input_file_id": "%s", "endpoint": "/v1/chat/completions", "completion_window": "24h"}
                """.formatted(fileId);
        HttpResponse<String> response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/batches", body, key.rawKey());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        batchId = json.readTree(response.body()).get("id").asString();
    }

    @When("that key retrieves the batch")
    public void thatKeyRetrievesTheBatch() throws Exception {
        lastResponse = getWithKey("/v1/batches/" + batchId, key.rawKey());
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(200);
        batch = json.readTree(lastResponse.body());
    }

    @When("a different API key retrieves the batch")
    public void aDifferentApiKeyRetrievesTheBatch() throws Exception {
        String other = AcceptanceEnvironment.createApiKey(null, null, null);
        lastResponse = getWithKey("/v1/batches/" + batchId, other);
    }

    @When("a client retrieves batch {string} without an API key")
    public void aClientRetrievesABatchWithoutAKey(String id) throws Exception {
        lastResponse = client.get(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/batches/" + id);
    }

    @Then("the batch status is {string} with {int} completed requests")
    public void theBatchStatusIs(String status, int completed) {
        assertThat(batch.get("object").asString()).isEqualTo("batch");
        assertThat(batch.get("id").asString()).isEqualTo(batchId);
        assertThat(batch.get("status").asString()).isEqualTo(status);
        assertThat(batch.get("request_counts").get("completed").asInt()).isEqualTo(completed);
        assertThat(batch.get("output_file_id").asString()).isNotBlank();
    }

    @When("that key downloads the batch results")
    public void thatKeyDownloadsTheBatchResults() throws Exception {
        lastResponse = getWithKey("/v1/files/" + batch.get("output_file_id").asString() + "/content", key.rawKey());
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(200);
    }

    @Then("the results have {int} lines in OpenAI's batch output format")
    public void theResultsAreInOpenAiOutputFormat(int count) {
        List<JsonNode> lines = lastResponse.body().lines().filter(line -> !line.isBlank()).map(json::readTree).toList();
        assertThat(lines).hasSize(count);
        assertThat(lines).allSatisfy(line -> {
            assertThat(line.get("custom_id").asString()).startsWith("req-");
            assertThat(line.get("response").get("status_code").asInt()).isEqualTo(200);
            assertThat(line.get("response").get("body").get("usage").get("total_tokens").asInt()).isPositive();
        });
    }

    @Then("the key's budget shows {long} tokens used at batch prices")
    public void theKeysBudgetShowsBatchUsage(long tokens) throws Exception {
        Instant deadline = Instant.now().plus(USAGE_WAIT);
        JsonNode forecast = readForecast();
        while (forecast.get("tokens_to_date").asLong() < tokens && Instant.now().isBefore(deadline)) {
            Thread.sleep(250);
            forecast = readForecast();
        }
        assertThat(forecast.get("tokens_to_date").asLong()).isEqualTo(tokens);
        // mock-primary's "mock" model costs $0.50 / $1.50 per 1M tokens; each of the
        // 2 results uses 10 prompt and 12 completion tokens, so $0.000046 at full
        // price and $0.000023 at the default 50% batch discount.
        assertThat(new BigDecimal(forecast.get("cost_to_date_usd").asString())).isEqualByComparingTo("0.000023");
    }

    @Then("the batch request is refused with status {int}")
    public void theBatchRequestIsRefused(int status) {
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(status);
    }

    @Given("an API key for batch work with a budget of {long} tokens")
    public void anApiKeyForBatchWorkWithABudget(long budget) {
        key = AcceptanceEnvironment.createApiKeyWithId(null, null, budget);
    }

    @When("that key tries to create a batch from the uploaded file")
    public void thatKeyTriesToCreateABatch() throws Exception {
        String body = """
                {"input_file_id": "%s", "endpoint": "/v1/chat/completions", "completion_window": "24h"}
                """.formatted(fileId);
        lastResponse = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/batches", body, key.rawKey());
    }

    @When("that key creates an Anthropic message batch of {int} requests for model {string}")
    public void thatKeyCreatesAnAnthropicMessageBatch(int count, String model) throws Exception {
        String requests = String.join(",", IntStream.range(0, count)
                .mapToObj(i -> """
                        {"custom_id":"req-%d","params":{"model":"%s","max_tokens":64,"messages":[{"role":"user","content":"batch %d"}]}}"""
                        .formatted(i, model, i))
                .toList());
        HttpResponse<String> response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/messages/batches",
                "{\"requests\":[" + requests + "]}", key.rawKey());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        JsonNode created = json.readTree(response.body());
        assertThat(created.get("type").asString()).isEqualTo("message_batch");
        batchId = created.get("id").asString();
    }

    @When("that key retrieves the message batch")
    public void thatKeyRetrievesTheMessageBatch() throws Exception {
        lastResponse = client.get(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/messages/batches/" + batchId,
                Map.of("x-api-key", key.rawKey()));
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(200);
        batch = json.readTree(lastResponse.body());
    }

    @Then("the message batch has ended with {int} succeeded requests")
    public void theMessageBatchHasEnded(int succeeded) {
        assertThat(batch.get("processing_status").asString()).isEqualTo("ended");
        assertThat(batch.get("request_counts").get("succeeded").asInt()).isEqualTo(succeeded);
        assertThat(batch.get("results_url").asString()).endsWith("/results");
    }

    @When("that key reads the message batch results")
    public void thatKeyReadsTheMessageBatchResults() throws Exception {
        lastResponse = client.get(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/messages/batches/" + batchId + "/results",
                Map.of("x-api-key", key.rawKey()));
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(200);
    }

    @Then("the message batch results have {int} succeeded lines")
    public void theMessageBatchResultsHaveSucceededLines(int count) {
        List<JsonNode> lines = lastResponse.body().lines().filter(line -> !line.isBlank()).map(json::readTree).toList();
        assertThat(lines).hasSize(count);
        assertThat(lines).allSatisfy(line -> {
            assertThat(line.get("custom_id").asString()).startsWith("req-");
            assertThat(line.get("result").get("type").asString()).isEqualTo("succeeded");
            assertThat(line.get("result").get("message").get("type").asString()).isEqualTo("message");
        });
    }

    private JsonNode readForecast() throws Exception {
        HttpResponse<String> response = client.get(AcceptanceEnvironment.gatewayBaseUrl() + "/admin/keys/" + key.id() + "/forecast",
                Map.of("X-Aether-Admin-Key", AcceptanceEnvironment.adminApiKey()));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json.readTree(response.body());
    }

    private HttpResponse<String> getWithKey(String path, String rawKey) throws Exception {
        return client.get(AcceptanceEnvironment.gatewayBaseUrl() + path, Map.of("Authorization", "Bearer " + rawKey));
    }

    private HttpResponse<String> uploadFile(String jsonl) throws Exception {
        String boundary = "aether-" + UUID.randomUUID();
        String body = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"purpose\"\r\n\r\nbatch\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"input.jsonl\"\r\n"
                + "Content-Type: application/jsonl\r\n\r\n"
                + jsonl + "\r\n"
                + "--" + boundary + "--\r\n";
        HttpRequest request = HttpRequest.newBuilder(URI.create(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/files"))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + key.rawKey())
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
