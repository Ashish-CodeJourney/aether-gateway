package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.mcp.McpAccessPolicy;
import com.aether.gateway.core.port.McpAccessPort;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

class McpAccessAdminControllerTest {

    private static final String KEY = "11111111-1111-1111-1111-111111111111";
    private static final String UNKNOWN = "22222222-2222-2222-2222-222222222222";

    private static final class FakeAccess implements McpAccessPort {
        private final Map<String, McpAccessPolicy> byKey = new ConcurrentHashMap<>(Map.of(KEY, McpAccessPolicy.NONE));

        @Override
        public Optional<McpAccessPolicy> mcpAccessFor(String keyId) {
            return Optional.ofNullable(byKey.get(keyId));
        }

        @Override
        public boolean updateMcpAccess(String keyId, McpAccessPolicy policy) {
            return byKey.computeIfPresent(keyId, (k, v) -> policy) != null;
        }
    }

    private static WebTestClient clientFor(FakeAccess access) {
        return WebTestClient.bindToController(new McpAccessAdminController(access, Schedulers.immediate())).build();
    }

    private static WebTestClient.ResponseSpec put(FakeAccess access, String key, String body) {
        return clientFor(access).put().uri("/admin/api-keys/{id}/mcp-access", key)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    @Test
    void aNewKeyHasNoServers() {
        clientFor(new FakeAccess()).get().uri("/admin/api-keys/{id}/mcp-access", KEY).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.servers").isEmpty();
    }

    @Test
    void grantsServersAndToolsAndReadsThemBackSorted() {
        var access = new FakeAccess();

        put(access, KEY, "{\"servers\":{\"github\":[\"search_issues\",\"get_issue\"],\"docs\":[\"*\"]}}")
                .expectStatus().isOk()
                .expectBody().jsonPath("$.servers.github[0]").isEqualTo("get_issue");

        assertThat(access.mcpAccessFor(KEY)).contains(new McpAccessPolicy(Map.of(
                "github", Set.of("search_issues", "get_issue"), "docs", Set.of("*"))));
        clientFor(access).get().uri("/admin/api-keys/{id}/mcp-access", KEY).exchange()
                .expectBody()
                .jsonPath("$.servers.github[0]").isEqualTo("get_issue")
                .jsonPath("$.servers.github[1]").isEqualTo("search_issues")
                .jsonPath("$.servers.docs[0]").isEqualTo("*");
    }

    @Test
    void rejectsInvalidGrantsAsABadRequest() {
        var access = new FakeAccess();

        put(access, KEY, "{\"servers\":{\"Bad Name\":[\"x\"]}}").expectStatus().isBadRequest();
        put(access, KEY, "{\"servers\":{\"github\":[\"no spaces\"]}}").expectStatus().isBadRequest();
        put(access, KEY, "{}").expectStatus().isBadRequest();

        assertThat(access.mcpAccessFor(KEY)).contains(McpAccessPolicy.NONE);
    }

    @Test
    void anUnknownKeyIsNotFound() {
        var access = new FakeAccess();

        clientFor(access).get().uri("/admin/api-keys/{id}/mcp-access", UNKNOWN).exchange().expectStatus().isNotFound();
        put(access, UNKNOWN, "{\"servers\":{\"github\":[\"*\"]}}").expectStatus().isNotFound();
    }

    @Test
    void setsAndClearsAToolCallsPerMinuteLimit() {
        var access = new FakeAccess();

        put(access, KEY, "{\"servers\":{\"docs\":[\"*\"]},\"tool_calls_per_minute\":30}")
                .expectStatus().isOk()
                .expectBody().jsonPath("$.tool_calls_per_minute").isEqualTo(30);
        assertThat(access.mcpAccessFor(KEY)).contains(new McpAccessPolicy(Map.of("docs", Set.of("*"))).withToolCallsPerMinute(30));

        put(access, KEY, "{\"servers\":{\"docs\":[\"*\"]}}")
                .expectStatus().isOk()
                .expectBody().jsonPath("$.tool_calls_per_minute").doesNotExist();
        put(access, KEY, "{\"servers\":{},\"tool_calls_per_minute\":0}").expectStatus().isBadRequest();
    }
}
