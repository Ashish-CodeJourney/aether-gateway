package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.AuditLogReceiver;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

public class AuditExportSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final GatewayClient client = new GatewayClient();
    private AcceptanceEnvironment.CreatedKey key;

    @Given("an API key without audit body capture")
    public void anApiKeyWithoutAuditBodyCapture() {
        key = AcceptanceEnvironment.createApiKeyWithId(null, null, null);
    }

    @When("the key sends a chat completion with the prompt {string}")
    public void theKeySendsAChatCompletionWithThePrompt(String prompt) throws Exception {
        String body = JSON.writeValueAsString(Map.of("model", "mock", "messages", List.of(Map.of("role", "user", "content", prompt))));
        HttpResponse<String> response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions",
                body, key.rawKey(), Map.of("X-Aether-No-Cache", "true"));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    @Then("an audit record for the request reaches the OTLP endpoint with its route, provider and model")
    public void anAuditRecordReachesTheOtlpEndpoint() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        Optional<String> record = Optional.empty();
        while (record.isEmpty() && System.currentTimeMillis() < deadline) {
            record = AuditLogReceiver.bodies().stream().filter(b -> b.contains(key.id())).findFirst();
            if (record.isEmpty()) {
                Thread.sleep(200);
            }
        }
        assertThat(record).as("audit record for key " + key.id()).isPresent();
        assertThat(record.get()).contains("aether.audit.route").contains("aether.audit.provider").contains("aether.audit.model");
    }

    @Then("no exported audit record contains {string}")
    public void noExportedAuditRecordContains(String text) {
        assertThat(AuditLogReceiver.bodies()).noneMatch(b -> b.contains(text));
    }
}
