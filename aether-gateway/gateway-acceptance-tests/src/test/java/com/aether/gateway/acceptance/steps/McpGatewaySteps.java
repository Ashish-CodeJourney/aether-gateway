package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import com.aether.gateway.acceptance.support.StubMcpServer;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.http.HttpResponse;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class McpGatewaySteps {

    private static final Map<String, String> STREAMABLE_HTTP_ACCEPT = Map.of("Accept", "application/json, text/event-stream");

    private static final long MINUTE_MILLIS = 60_000;
    private static final long ROOM_FOR_THE_CALLS_MILLIS = 15_000;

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

    private StubMcpServer stub;

    @io.cucumber.java.After("@mcp")
    public void stopStub() {
        if (stub != null) {
            stub.close();
        }
    }

    @Given("a stub MCP server registered as {string} offering tools {string}")
    public void aStubMcpServerRegistered(String name, String tools) throws Exception {
        stub = new StubMcpServer(java.util.List.of(tools.split(",")));
        java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create(AcceptanceEnvironment.gatewayBaseUrl() + "/admin/mcp/servers/" + name))
                .header("X-Aether-Admin-Key", AcceptanceEnvironment.adminApiKey()).DELETE().build(),
                HttpResponse.BodyHandlers.discarding());
        HttpResponse<String> registered = AcceptanceEnvironment.adminPost("/admin/mcp/servers",
                "{\"name\":\"" + name + "\",\"url\":\"" + stub.url() + "\"}");
        assertThat(registered.statusCode()).as(registered.body()).isEqualTo(201);
    }

    @Given("an API key granted only tool {string} on {string}")
    public void anApiKeyGrantedOnlyTool(String tool, String server) {
        grant("{\"servers\":{\"" + server + "\":[\"" + tool + "\"]}}");
    }

    @Given("an API key granted all tools on {string} with {int} tool call(s) per minute")
    public void anApiKeyGrantedAllToolsWithLimit(String server, int limit) throws InterruptedException {
        grant("{\"servers\":{\"" + server + "\":[\"*\"]},\"tool_calls_per_minute\":" + limit + "}");
        awaitRoomInTheCurrentMinute();
    }

    /** The limit counts per calendar minute, so calls on both sides of a minute boundary do not add up. */
    private static void awaitRoomInTheCurrentMinute() throws InterruptedException {
        long untilNextMinute = MINUTE_MILLIS - System.currentTimeMillis() % MINUTE_MILLIS;
        if (untilNextMinute < ROOM_FOR_THE_CALLS_MILLIS) {
            Thread.sleep(untilNextMinute);
        }
    }

    private void grant(String body) {
        var key = AcceptanceEnvironment.createApiKeyWithId(null, null, null);
        apiKey = key.rawKey();
        HttpResponse<String> granted = AcceptanceEnvironment.adminPut("/admin/api-keys/" + key.id() + "/mcp-access", body);
        assertThat(granted.statusCode()).as(granted.body()).isEqualTo(200);
    }

    @When("that key lists the tools on {string}")
    public void thatKeyListsTheTools(String server) throws Exception {
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/mcp/" + server,
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}", apiKey, STREAMABLE_HTTP_ACCEPT);
    }

    @Then("the listed tools are exactly {string}")
    public void theListedToolsAreExactly(String tools) {
        assertThat(response.statusCode()).isEqualTo(200);
        var listed = JSON.readTree(response.body()).path("result").path("tools").values().stream()
                .map(tool -> tool.path("name").asString()).toList();
        assertThat(listed).containsExactly(tools.split(","));
    }

    @When("that key calls tool {string} on {string}")
    public void thatKeyCallsTool(String tool, String server) throws Exception {
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/mcp/" + server,
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool + "\",\"arguments\":{}}}",
                apiKey, STREAMABLE_HTTP_ACCEPT);
    }

    @Then("the tool call succeeds")
    public void theToolCallSucceeds() {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(JSON.readTree(response.body()).path("result").path("isError").asBoolean(true)).isFalse();
    }

    @Then("the tool call is refused with JSON-RPC error {int}")
    public void theToolCallIsRefused(int code) {
        assertThat(JSON.readTree(response.body()).path("error").path("code").asInt()).isEqualTo(code);
    }

    @Then("the stub MCP server never received a call to {string}")
    public void theStubNeverReceived(String tool) {
        assertThat(stub.calledTools()).doesNotContain(tool);
    }

    @Then("the MCP tool-call audit records {string} on {string} as {string}")
    public void theAuditRecords(String tool, String server, String outcome) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000;
        while (true) {
            HttpResponse<String> calls = AcceptanceEnvironment.adminGet("/admin/mcp/tool-calls?limit=200");
            boolean found = JSON.readTree(calls.body()).values().stream().anyMatch(call ->
                    tool.equals(call.path("tool").asString()) && server.equals(call.path("server").asString())
                            && outcome.equals(call.path("outcome").asString()));
            if (found) {
                return;
            }
            assertThat(System.currentTimeMillis()).as("audit row for %s/%s=%s", server, tool, outcome).isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();

    private static String jsonRpc(String method) {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":{}}";
    }
}
