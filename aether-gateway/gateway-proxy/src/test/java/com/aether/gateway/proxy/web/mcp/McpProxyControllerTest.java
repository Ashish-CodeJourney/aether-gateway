package com.aether.gateway.proxy.web.mcp;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RequestMetrics;
import com.aether.gateway.core.domain.mcp.McpAccessPolicy;
import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import com.aether.gateway.core.domain.mcp.McpServer;
import com.aether.gateway.core.domain.mcp.McpToolCall;
import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.port.McpAccessPort;
import com.aether.gateway.core.port.McpServerRegistryPort;
import com.aether.gateway.core.port.McpToolCallLogPort;
import com.aether.gateway.core.port.MetricsPort;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class McpProxyControllerTest {

    private static final String RAW_KEY = "ak_live_test_key";
    private static final String KEY_ID = "11111111-1111-1111-1111-111111111111";
    private static final String SECRET = "upstream-secret-value";
    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}}";
    private static final String TOOLS_LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";

    private static String toolsCall(String tool, String arguments) {
        return "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool + "\",\"arguments\":" + arguments + "}}";
    }

    private static final class RecordingMetrics implements MetricsPort {
        private final List<String> toolCalls = new CopyOnWriteArrayList<>();

        @Override
        public void recordRequest(RequestMetrics metrics) {
        }

        @Override
        public void recordBreakerState(String provider, String model, String state) {
        }

        @Override
        public void streamStarted() {
        }

        @Override
        public void streamEnded() {
        }

        @Override
        public void sessionRejected(String reason) {
        }

        @Override
        public void unpricedRequest(String provider, String model) {
        }

        @Override
        public void recordPiiDetections(Map<PiiCategory, Long> detections, PiiMode action) {
        }

        @Override
        public void recordMcpToolCall(String server, String tool, McpCallOutcome outcome, Duration duration) {
            toolCalls.add(server + "/" + tool + "=" + outcome.wireName());
        }
    }

    private record Fixture(WebTestClient client, List<McpToolCall> audit, List<RequestLogEntry> requestLog, RecordingMetrics metrics) {
    }

    private StubMcpServer upstream;

    @AfterEach
    void stopUpstream() {
        if (upstream != null) {
            upstream.close();
        }
    }

    private McpProxySettings settings = McpProxySettings.DEFAULTS;
    private com.aether.gateway.core.domain.pii.PiiPolicy piiPolicy = com.aether.gateway.core.domain.pii.PiiPolicy.OFF;

    private Fixture fixture(StubMcpServer stub, McpAccessPolicy policy, Map<String, String> environment) {
        upstream = stub;
        List<McpToolCall> audit = new CopyOnWriteArrayList<>();
        List<RequestLogEntry> requestLog = new CopyOnWriteArrayList<>();
        var metrics = new RecordingMetrics();
        McpServerRegistryPort registry = new McpServerRegistryPort() {
            private final McpServer github = new McpServer("github", stub.url(), "GITHUB_MCP_TOKEN", NOW);

            @Override
            public boolean register(McpServer server) {
                return false;
            }

            @Override
            public Optional<McpServer> find(String name) {
                return Optional.of(github).filter(s -> s.name().equals(name));
            }

            @Override
            public List<McpServer> list() {
                return List.of(github);
            }

            @Override
            public boolean delete(String name) {
                return false;
            }
        };
        McpAccessPort access = new McpAccessPort() {
            @Override
            public Optional<McpAccessPolicy> mcpAccessFor(String keyId) {
                return Optional.of(policy).filter(p -> keyId.equals(KEY_ID));
            }

            @Override
            public boolean updateMcpAccess(String keyId, McpAccessPolicy p) {
                return false;
            }
        };
        McpToolCallLogPort callLog = new McpToolCallLogPort() {
            @Override
            public void record(McpToolCall call) {
                audit.add(call);
            }

            @Override
            public List<McpToolCall> recent(int limit) {
                return List.copyOf(audit);
            }
        };
        var controller = new McpProxyController(
                raw -> Optional.of(new ApiKeyContext(KEY_ID, null, null, null, null)).filter(k -> raw.equals(RAW_KEY)),
                registry, access, callLog, requestLog::add, metrics, WebClient.builder().build(), environment::get,
                InstantSource.fixed(NOW), Schedulers.immediate());
        controller.setIpAllowlist(ipAllowlist);
        controller.setSettings(settings);
        controller.setPiiPolicies(keyId -> piiPolicy);
        return new Fixture(WebTestClient.bindToController(controller).build(), audit, requestLog, metrics);
    }

    private Fixture fixture(StubMcpServer stub, McpAccessPolicy policy) {
        return fixture(stub, policy, Map.of("GITHUB_MCP_TOKEN", SECRET));
    }

    private static McpAccessPolicy grant(String... tools) {
        return new McpAccessPolicy(Map.of("github", Set.of(tools)));
    }

    private static WebTestClient.RequestBodySpec post(Fixture fixture, String server) {
        return fixture.client().post().uri("/mcp/{server}", server)
                .header("Authorization", "Bearer " + RAW_KEY)
                .header("Accept", "application/json, text/event-stream")
                .header("MCP-Protocol-Version", "2025-11-25")
                .contentType(MediaType.APPLICATION_JSON);
    }

    private final com.aether.gateway.quota.inmemory.InMemoryIpAllowlistStore ipAllowlist =
            new com.aether.gateway.quota.inmemory.InMemoryIpAllowlistStore();

    @Test
    void refusesAKeyUsedFromOutsideItsIpAllowlistBeforeContactingTheServer() throws IOException {
        ipAllowlist.save(KEY_ID, com.aether.gateway.core.domain.IpAllowlist.of(List.of("10.0.0.0/8")));
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github").bodyValue(INITIALIZE).exchange()
                .expectStatus().isForbidden()
                .expectBody().jsonPath("$.error.message").value(message -> assertThat(message.toString()).contains("may not be used from address"));

        assertThat(upstream.received()).isEmpty();
    }

    @Test
    void refusesARequestWithoutAValidAetherKey() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        fixture.client().post().uri("/mcp/github").contentType(MediaType.APPLICATION_JSON).bodyValue(INITIALIZE).exchange()
                .expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.error.code").isEqualTo(-32001);
        fixture.client().post().uri("/mcp/github").header("Authorization", "Bearer wrong")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(INITIALIZE).exchange()
                .expectStatus().isUnauthorized();

        assertThat(upstream.received()).isEmpty();
    }

    @Test
    void anUnknownServerAndAServerTheKeyIsNotGrantedLookTheSame() throws IOException {
        var fixture = fixture(StubMcpServer.json(), new McpAccessPolicy(Map.of("docs", Set.of("*"))));

        post(fixture, "github").bodyValue(INITIALIZE).exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.error.message").isEqualTo("No MCP server named 'github' is available to this API key");
        post(fixture, "nope").bodyValue(INITIALIZE).exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.error.message").isEqualTo("No MCP server named 'nope' is available to this API key");

        assertThat(upstream.received()).isEmpty();
    }

    @Test
    void forwardsInitializeWithTheUpstreamCredentialNeverTheAetherKeyAndRelaysTheSession() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github").bodyValue(INITIALIZE).exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Mcp-Session-Id", "upstream-session-1")
                .expectBody().jsonPath("$.result.serverInfo.name").isEqualTo("stub");

        var received = upstream.received().getFirst();
        assertThat(received.body()).isEqualTo(INITIALIZE);
        assertThat(received.header("Authorization")).isEqualTo("Bearer " + SECRET);
        assertThat(received.header("MCP-Protocol-Version")).isEqualTo("2025-11-25");
        assertThat(received.header("Accept")).contains("text/event-stream");
        assertThat(received.headers().values()).noneMatch(value -> value.contains(RAW_KEY));
    }

    @Test
    void forwardsTheMcpSessionHeaderOnLaterRequestsAndNotifications() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github").header("Mcp-Session-Id", "upstream-session-1")
                .bodyValue("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").exchange()
                .expectStatus().isAccepted();

        assertThat(upstream.received().getFirst().header("Mcp-Session-Id")).isEqualTo("upstream-session-1");
    }

    @Test
    void toolsListShowsOnlyTheToolsTheKeyMayCall() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("get_issue", "search_issues"));

        post(fixture, "github").bodyValue(TOOLS_LIST).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.result.tools.length()").isEqualTo(2)
                .jsonPath("$.result.tools[0].name").isEqualTo("get_issue")
                .jsonPath("$.result.tools[1].name").isEqualTo("search_issues");
    }

    @Test
    void toolsListStreamedAsSseIsFilteredToo() throws IOException {
        var fixture = fixture(StubMcpServer.sse(), grant("get_issue"));

        String body = post(fixture, "github").bodyValue(TOOLS_LIST).exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).contains("notifications/progress").contains("get_issue")
                .doesNotContain("search_issues").doesNotContain("delete_repo");
    }

    @Test
    void anAllowedToolCallIsForwardedAuditedAndCounted() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("get_issue"));

        post(fixture, "github").bodyValue(toolsCall("get_issue", "{\"number\":42}")).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.result.content[0].text").isEqualTo("ran get_issue");

        assertThat(fixture.audit()).singleElement().satisfies(call -> {
            assertThat(call.apiKeyId()).isEqualTo(KEY_ID);
            assertThat(call.server()).isEqualTo("github");
            assertThat(call.tool()).isEqualTo("get_issue");
            assertThat(call.outcome()).isEqualTo(McpCallOutcome.OK);
            assertThat(call.argumentsSha256()).isEqualTo(McpJsonRpc.argumentsSha256(
                    ((McpJsonRpc.Message) McpJsonRpc.parse(toolsCall("get_issue", "{\"number\":42}").getBytes())).arguments()));
            assertThat(call.sessionId()).isNull();
            assertThat(call.createdAt()).isEqualTo(NOW);
        });
        assertThat(fixture.metrics().toolCalls).containsExactly("github/get_issue=ok");
        assertThat(fixture.requestLog()).isEmpty();
    }

    @Test
    void aDisallowedToolCallIsRefusedWithAJsonRpcErrorNeverForwardedAndAudited() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("get_issue"));

        post(fixture, "github").bodyValue(toolsCall("delete_repo", "{\"repo\":\"x\"}")).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.id").isEqualTo(3)
                .jsonPath("$.error.code").isEqualTo(-32602)
                .jsonPath("$.error.message").isEqualTo("Tool 'delete_repo' is not allowed for this API key");

        assertThat(upstream.received()).isEmpty();
        assertThat(fixture.audit()).singleElement()
                .satisfies(call -> assertThat(call.outcome()).isEqualTo(McpCallOutcome.DENIED));
        assertThat(fixture.metrics().toolCalls).containsExactly("github/delete_repo=denied");
    }

    @Test
    void aStreamedToolCallPassesThroughAndItsToolErrorIsAudited() throws IOException {
        var fixture = fixture(StubMcpServer.sse(), grant("*"));

        String body = post(fixture, "github").bodyValue(toolsCall("search_issues", "{\"fail\":true}")).exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).contains("notifications/progress").contains("ran search_issues");
        assertThat(fixture.audit()).singleElement()
                .satisfies(call -> assertThat(call.outcome()).isEqualTo(McpCallOutcome.TOOL_ERROR));
    }

    @Test
    void aToolCallInAnAetherSessionAppearsInThatSessionsRequestLog() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github").header("X-Aether-Session-Id", "agent-run-7")
                .bodyValue(toolsCall("get_issue", "{}")).exchange().expectStatus().isOk().expectBody().jsonPath("$.result").exists();

        assertThat(fixture.audit()).singleElement().satisfies(call -> assertThat(call.sessionId()).isEqualTo("agent-run-7"));
        assertThat(fixture.requestLog()).singleElement().satisfies(entry -> {
            assertThat(entry.sessionId()).isEqualTo("agent-run-7");
            assertThat(entry.apiKeyId()).isEqualTo(UUID.fromString(KEY_ID));
            assertThat(entry.routeAlias()).isEqualTo("mcp/github");
            assertThat(entry.provider()).isEqualTo("mcp");
            assertThat(entry.model()).isEqualTo("github");
            assertThat(entry.toolCalls()).containsExactly("get_issue");
            assertThat(entry.status()).isEqualTo("OK");
            assertThat(entry.createdAt()).isEqualTo(NOW);
        });
    }

    @Test
    void aToolCallForACustomerAndFeatureIsAttributedInTheRequestLog() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github")
                .header("X-Aether-Customer-Id", "acme")
                .header("X-Aether-Feature-Id", "issue-triage")
                .bodyValue(toolsCall("get_issue", "{}")).exchange().expectStatus().isOk().expectBody().jsonPath("$.result").exists();

        assertThat(fixture.requestLog()).singleElement().satisfies(entry -> {
            assertThat(entry.customerId()).isEqualTo("acme");
            assertThat(entry.featureId()).isEqualTo("issue-triage");
            assertThat(entry.toolCalls()).containsExactly("get_issue");
        });
    }

    @Test
    void anInvalidAttributionHeaderIsABadRequest() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github").header("X-Aether-Customer-Id", "not valid!")
                .bodyValue(toolsCall("get_issue", "{}")).exchange().expectStatus().isBadRequest();

        assertThat(upstream.received()).isEmpty();
    }

    @Test
    void aMalformedSessionHeaderIsABadRequest() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github").header("X-Aether-Session-Id", "has spaces")
                .bodyValue(toolsCall("get_issue", "{}")).exchange().expectStatus().isBadRequest();

        assertThat(upstream.received()).isEmpty();
    }

    @Test
    void anMcpNameHeaderThatDisagreesWithTheBodyIsRejected() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("get_issue"));

        post(fixture, "github").header("Mcp-Method", "tools/call").header("Mcp-Name", "get_issue")
                .bodyValue(toolsCall("delete_repo", "{}")).exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.error.code").isEqualTo(-32020);

        assertThat(upstream.received()).isEmpty();
    }

    @Test
    void malformedJsonAndBatchesAreRejectedBeforeReachingTheUpstream() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github").bodyValue("{oops").exchange().expectStatus().isBadRequest()
                .expectBody().jsonPath("$.error.code").isEqualTo(-32700);
        post(fixture, "github").bodyValue("[" + TOOLS_LIST + "]").exchange().expectStatus().isBadRequest()
                .expectBody().jsonPath("$.error.code").isEqualTo(-32600);

        assertThat(upstream.received()).isEmpty();
    }

    @Test
    void aMissingUpstreamCredentialFailsClosedWithoutCallingTheUpstream() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*"), Map.of());

        post(fixture, "github").bodyValue(INITIALIZE).exchange()
                .expectStatus().isEqualTo(502)
                .expectBody().jsonPath("$.error.message").isEqualTo("The gateway has no credential configured for MCP server 'github'");

        assertThat(upstream.received()).isEmpty();
    }

    @Test
    void anUnreachableUpstreamIsABadGatewayAndAToolCallIsAuditedAsAnUpstreamError() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*"));
        upstream.close();

        post(fixture, "github").bodyValue(toolsCall("get_issue", "{}")).exchange()
                .expectStatus().isEqualTo(502)
                .expectBody().jsonPath("$.id").isEqualTo(3).jsonPath("$.error.code").isEqualTo(-32603);

        assertThat(fixture.audit()).singleElement()
                .satisfies(call -> assertThat(call.outcome()).isEqualTo(McpCallOutcome.UPSTREAM_ERROR));
    }

    @Test
    void getIsNotOfferedAndDeleteEndsTheUpstreamSession() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        fixture.client().get().uri("/mcp/github").header("Authorization", "Bearer " + RAW_KEY).exchange()
                .expectStatus().isEqualTo(405);
        fixture.client().delete().uri("/mcp/github").header("Authorization", "Bearer " + RAW_KEY)
                .header("Mcp-Session-Id", "upstream-session-1").exchange()
                .expectStatus().isNoContent();

        assertThat(upstream.received()).singleElement().satisfies(r -> {
            assertThat(r.method()).isEqualTo("DELETE");
            assertThat(r.header("Mcp-Session-Id")).isEqualTo("upstream-session-1");
            assertThat(r.header("Authorization")).isEqualTo("Bearer " + SECRET);
        });
    }

    @Test
    void toolCallsBeyondTheKeysPerMinuteLimitAreRefusedAuditedAndNotForwarded() throws IOException {
        var fixture = fixture(StubMcpServer.json(), grant("*").withToolCallsPerMinute(2));

        post(fixture, "github").bodyValue(toolsCall("get_issue", "{}")).exchange().expectStatus().isOk();
        post(fixture, "github").bodyValue(toolsCall("get_issue", "{}")).exchange().expectStatus().isOk();
        post(fixture, "github").bodyValue(toolsCall("get_issue", "{}")).exchange()
                .expectStatus().isEqualTo(429)
                .expectHeader().exists("Retry-After")
                .expectBody().jsonPath("$.id").isEqualTo(3).jsonPath("$.error.code").isEqualTo(-32029);
        post(fixture, "github").bodyValue(TOOLS_LIST).exchange().expectStatus().isOk();

        assertThat(upstream.received()).hasSize(3);
        assertThat(fixture.audit()).extracting(McpToolCall::outcome)
                .containsExactly(McpCallOutcome.OK, McpCallOutcome.OK, McpCallOutcome.RATE_LIMITED);
        assertThat(fixture.metrics().toolCalls).contains("github/get_issue=rate_limited");
    }

    @Test
    void aToolCallResponseLargerThanTheLimitIsReplacedByAnErrorAndAudited() throws IOException {
        settings = new McpProxySettings(16 * 1024, false);
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github").bodyValue(toolsCall("big", "{}")).exchange()
                .expectStatus().isEqualTo(502)
                .expectBody().jsonPath("$.id").isEqualTo(3).jsonPath("$.error.code").isEqualTo(-32603)
                .jsonPath("$.error.message").value(m -> assertThat(m.toString()).contains("larger than"));
        post(fixture, "github").bodyValue(toolsCall("get_issue", "{}")).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.result.content[0].text").isEqualTo("ran get_issue");

        assertThat(fixture.audit()).extracting(McpToolCall::outcome)
                .containsExactly(McpCallOutcome.RESPONSE_TOO_LARGE, McpCallOutcome.OK);
    }

    @Test
    void aToolsListResponseLargerThanTheLimitIsABadGateway() throws IOException {
        settings = new McpProxySettings(64, false);
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github").bodyValue(TOOLS_LIST).exchange().expectStatus().isEqualTo(502)
                .expectBody().jsonPath("$.error.code").isEqualTo(-32603);
    }

    @Test
    void withPiiScreeningOnRedactsPersonalDataInToolArgumentsAndResults() throws IOException {
        settings = new McpProxySettings(McpProxySettings.DEFAULTS.maxResponseBytes(), true);
        piiPolicy = com.aether.gateway.core.domain.pii.PiiPolicy.of(PiiMode.REDACT);
        var fixture = fixture(StubMcpServer.sse(), grant("*"));

        String body = post(fixture, "github").bodyValue(toolsCall("echo", "{\"text\":\"mail jane@example.com\"}")).exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(upstream.received().getFirst().body()).doesNotContain("jane@example.com").contains("[EMAIL_1]");
        assertThat(body).contains("notifications/progress").doesNotContain("ops@example.org").contains("you said mail [EMAIL_1]");
        assertThat(fixture.audit()).singleElement().satisfies(call -> assertThat(call.outcome()).isEqualTo(McpCallOutcome.OK));
    }

    @Test
    void withPiiScreeningOnABlockPolicyRefusesToolArgumentsWithPersonalData() throws IOException {
        settings = new McpProxySettings(McpProxySettings.DEFAULTS.maxResponseBytes(), true);
        piiPolicy = com.aether.gateway.core.domain.pii.PiiPolicy.of(PiiMode.BLOCK);
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github").bodyValue(toolsCall("echo", "{\"text\":\"mail jane@example.com\"}")).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.error.code").isEqualTo(-32602)
                .jsonPath("$.error.message").value(m -> assertThat(m.toString()).contains("EMAIL"));

        assertThat(upstream.received()).isEmpty();
        assertThat(fixture.audit()).singleElement().satisfies(call -> assertThat(call.outcome()).isEqualTo(McpCallOutcome.PII_BLOCKED));
    }

    @Test
    void withPiiScreeningOffToolTrafficPassesUnchangedWhateverTheKeysPolicy() throws IOException {
        piiPolicy = com.aether.gateway.core.domain.pii.PiiPolicy.of(PiiMode.REDACT);
        var fixture = fixture(StubMcpServer.json(), grant("*"));

        post(fixture, "github").bodyValue(toolsCall("echo", "{\"text\":\"mail jane@example.com\"}")).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.result.content[0].text").isEqualTo("you said mail jane@example.com; owner ops@example.org");
    }
}
