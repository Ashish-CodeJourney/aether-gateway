package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import com.aether.gateway.core.domain.mcp.McpServer;
import com.aether.gateway.core.domain.mcp.McpToolCall;
import com.aether.gateway.core.port.McpServerRegistryPort;
import com.aether.gateway.core.port.McpToolCallLogPort;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

class McpServersAdminControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-01T09:30:00Z");

    private static final class FakeRegistry implements McpServerRegistryPort {
        private final Map<String, McpServer> servers = new ConcurrentHashMap<>();

        @Override
        public boolean register(McpServer server) {
            return servers.putIfAbsent(server.name(), server) == null;
        }

        @Override
        public Optional<McpServer> find(String name) {
            return Optional.ofNullable(servers.get(name));
        }

        @Override
        public List<McpServer> list() {
            return servers.values().stream().sorted(Comparator.comparing(McpServer::name)).toList();
        }

        @Override
        public boolean delete(String name) {
            return servers.remove(name) != null;
        }
    }

    private static final class FakeCallLog implements McpToolCallLogPort {
        private final List<McpToolCall> calls = new ArrayList<>();

        @Override
        public void record(McpToolCall call) {
            calls.addFirst(call);
        }

        @Override
        public List<McpToolCall> recent(int limit) {
            return calls.stream().limit(limit).toList();
        }
    }

    private record Fixture(FakeRegistry registry, FakeCallLog calls, WebTestClient client) {
    }

    private static Fixture fixture() {
        return fixture((name, url) -> {
        });
    }

    private static Fixture fixture(McpUpstreamUrlCheck urlCheck) {
        var registry = new FakeRegistry();
        var calls = new FakeCallLog();
        var controller = new McpServersAdminController(registry, calls, urlCheck, InstantSource.fixed(NOW), Schedulers.immediate());
        return new Fixture(registry, calls, WebTestClient.bindToController(controller).build());
    }

    private static WebTestClient.ResponseSpec register(Fixture fixture, String body) {
        return fixture.client().post().uri("/admin/mcp/servers").contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    @Test
    void registersAServerWithItsCredentialEnvironmentVariableName() {
        var fixture = fixture();

        register(fixture, "{\"name\":\"github\",\"url\":\"https://mcp.example.com/mcp\",\"credential_env\":\"GITHUB_MCP_TOKEN\"}")
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.name").isEqualTo("github")
                .jsonPath("$.url").isEqualTo("https://mcp.example.com/mcp")
                .jsonPath("$.credential_env").isEqualTo("GITHUB_MCP_TOKEN")
                .jsonPath("$.created_at").isEqualTo("2026-12-01T09:30:00Z");

        assertThat(fixture.registry().find("github"))
                .contains(new McpServer("github", "https://mcp.example.com/mcp", "GITHUB_MCP_TOKEN", NOW));
    }

    @Test
    void rejectsAnInvalidServerAsABadRequest() {
        var fixture = fixture();

        register(fixture, "{\"name\":\"Bad Name\",\"url\":\"https://mcp.example.com\"}").expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail").value(detail -> assertThat((String) detail).contains("name"));
        register(fixture, "{\"name\":\"docs\",\"url\":\"https://mcp.example.com\",\"credential_env\":\"sk-live-123\"}")
                .expectStatus().isBadRequest();

        assertThat(fixture.registry().list()).isEmpty();
    }

    @Test
    void rejectsAUrlTheSsrfCheckRefusesWithoutRegisteringIt() {
        var fixture = fixture((name, url) -> {
            throw new IllegalArgumentException("MCP server '" + name + "' resolves to a private address");
        });

        register(fixture, "{\"name\":\"internal\",\"url\":\"http://10.0.0.5/mcp\"}")
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail").isEqualTo("MCP server 'internal' resolves to a private address");

        assertThat(fixture.registry().find("internal")).isEmpty();
    }

    @Test
    void aDuplicateNameIsAConflict() {
        var fixture = fixture();
        register(fixture, "{\"name\":\"github\",\"url\":\"https://mcp.example.com/mcp\"}").expectStatus().isCreated();

        register(fixture, "{\"name\":\"github\",\"url\":\"https://other.example.com/mcp\"}").expectStatus().isEqualTo(409);

        assertThat(fixture.registry().find("github")).map(McpServer::url).contains("https://mcp.example.com/mcp");
    }

    @Test
    void listsReadsAndDeletesServers() {
        var fixture = fixture();
        register(fixture, "{\"name\":\"zeta\",\"url\":\"https://zeta.example.com/mcp\"}");
        register(fixture, "{\"name\":\"alpha\",\"url\":\"https://alpha.example.com/mcp\"}");

        fixture.client().get().uri("/admin/mcp/servers").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$[0].name").isEqualTo("alpha").jsonPath("$[1].name").isEqualTo("zeta");
        fixture.client().get().uri("/admin/mcp/servers/zeta").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.url").isEqualTo("https://zeta.example.com/mcp");
        fixture.client().delete().uri("/admin/mcp/servers/zeta").exchange().expectStatus().isNoContent();
        fixture.client().get().uri("/admin/mcp/servers/zeta").exchange().expectStatus().isNotFound();
        fixture.client().delete().uri("/admin/mcp/servers/zeta").exchange().expectStatus().isNotFound();
    }

    @Test
    void listsRecentToolCallsNewestFirstWithoutArguments() {
        var fixture = fixture();
        String keyId = UUID.randomUUID().toString();
        fixture.calls().record(new McpToolCall(UUID.randomUUID(), keyId, "github", "get_issue", "f".repeat(64), 12,
                McpCallOutcome.OK, "sess-9", NOW));
        fixture.calls().record(new McpToolCall(UUID.randomUUID(), keyId, "github", "delete_repo", "e".repeat(64), 0,
                McpCallOutcome.DENIED, null, NOW.plusSeconds(1)));

        fixture.client().get().uri("/admin/mcp/tool-calls?limit=1").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(1)
                .jsonPath("$[0].tool").isEqualTo("delete_repo")
                .jsonPath("$[0].outcome").isEqualTo("denied")
                .jsonPath("$[0].api_key_id").isEqualTo(keyId)
                .jsonPath("$[0].arguments_sha256").isEqualTo("e".repeat(64))
                .jsonPath("$[0].duration_ms").isEqualTo(0);
    }
}
