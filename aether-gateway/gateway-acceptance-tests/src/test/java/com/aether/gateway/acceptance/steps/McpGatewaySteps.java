package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.http.HttpResponse;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class McpGatewaySteps {

    private static final Map<String, String> STREAMABLE_HTTP_ACCEPT = Map.of("Accept", "application/json, text/event-stream");

    private final GatewayClient client = new GatewayClient();
    private HttpResponse<String> response;
    private String apiKey;

    @When("an operator registers an MCP server {string} at {string}")
    public void anOperatorRegistersAnMcpServer(String name, String url) throws Exception {
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/admin/mcp/servers",
                "{\"name\":\"" + name + "\",\"url\":\"" + url + "\"}", null,
                Map.of("X-Aether-Admin-Key", AcceptanceEnvironment.adminApiKey()));
    }

    @Then("the MCP server registration is rejected with status {int}")
    public void theRegistrationIsRejected(int status) {
        assertThat(response.statusCode()).isEqualTo(status);
    }

    @When("an MCP client posts an {string} request to {string} without an API key")
    public void anMcpClientPostsWithoutAKey(String method, String path) throws Exception {
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + path, jsonRpc(method), null, STREAMABLE_HTTP_ACCEPT);
    }

    @Given("an API key with no MCP grants")
    public void anApiKeyWithNoMcpGrants() {
        apiKey = AcceptanceEnvironment.createApiKey(null, null, null);
    }

    @When("that key posts an {string} request to {string}")
    public void thatKeyPosts(String method, String path) throws Exception {
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + path, jsonRpc(method), apiKey, STREAMABLE_HTTP_ACCEPT);
    }

    @Then("the MCP response has status {int} and a JSON-RPC error")
    public void theMcpResponseHasStatusAndAJsonRpcError(int status) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.body()).contains("\"jsonrpc\":\"2.0\"").contains("\"error\"");
    }

    private static String jsonRpc(String method) {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":{}}";
    }
}
