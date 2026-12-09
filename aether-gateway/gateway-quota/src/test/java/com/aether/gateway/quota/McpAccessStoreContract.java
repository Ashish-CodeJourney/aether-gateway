package com.aether.gateway.quota;

import com.aether.gateway.core.domain.mcp.McpAccessPolicy;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.McpAccessPort;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class McpAccessStoreContract {

    public record McpAccessStore(ApiKeyAdminPort keys, McpAccessPort access) {
    }

    protected abstract McpAccessStore store();

    private String newKeyId() {
        return store().keys().create("mcp-contract", List.of(), null, null, null, null).summary().id();
    }

    @Test
    void aNewKeyMayUseNoMcpServer() {
        assertThat(store().access().mcpAccessFor(newKeyId())).contains(McpAccessPolicy.NONE);
    }

    @Test
    void anUpdatedPolicyRoundTripsWithNamedToolsWildcardsAndEmptyGrants() {
        String keyId = newKeyId();
        var policy = new McpAccessPolicy(Map.of(
                "github", Set.of("search_issues", "get_issue"),
                "docs", Set.of(McpAccessPolicy.ALL_TOOLS),
                "jira", Set.of()));

        assertThat(store().access().updateMcpAccess(keyId, policy)).isTrue();

        assertThat(store().access().mcpAccessFor(keyId)).contains(policy);
    }

    @Test
    void anUpdateReplacesThePreviousGrantsEntirely() {
        String keyId = newKeyId();
        store().access().updateMcpAccess(keyId, new McpAccessPolicy(Map.of("github", Set.of("*"))));

        var narrower = new McpAccessPolicy(Map.of("docs", Set.of("search")));
        store().access().updateMcpAccess(keyId, narrower);

        assertThat(store().access().mcpAccessFor(keyId)).contains(narrower);
        store().access().updateMcpAccess(keyId, McpAccessPolicy.NONE);
        assertThat(store().access().mcpAccessFor(keyId)).contains(McpAccessPolicy.NONE);
    }

    @Test
    void grantsAreIsolatedPerKey() {
        String first = newKeyId();
        String second = newKeyId();

        store().access().updateMcpAccess(first, new McpAccessPolicy(Map.of("github", Set.of("*"))));

        assertThat(store().access().mcpAccessFor(second)).contains(McpAccessPolicy.NONE);
    }

    @Test
    void anUnknownKeyHasNoPolicyAndCannotBeGranted() {
        String unknown = UUID.randomUUID().toString();

        assertThat(store().access().mcpAccessFor(unknown)).isEmpty();
        assertThat(store().access().mcpAccessFor("not-a-uuid")).isEmpty();
        assertThat(store().access().updateMcpAccess(unknown, new McpAccessPolicy(Map.of("github", Set.of("*"))))).isFalse();
    }

    @Test
    void deletingAKeyRemovesItsGrants() {
        String keyId = newKeyId();
        store().access().updateMcpAccess(keyId, new McpAccessPolicy(Map.of("github", Set.of("*"))));

        store().keys().delete(keyId);

        assertThat(store().access().mcpAccessFor(keyId)).isEmpty();
    }

    @Test
    void aToolCallRateLimitRoundTripsAndCanBeCleared() {
        String keyId = newKeyId();
        var limited = new McpAccessPolicy(Map.of("github", Set.of("*"))).withToolCallsPerMinute(12);

        store().access().updateMcpAccess(keyId, limited);
        assertThat(store().access().mcpAccessFor(keyId)).contains(limited);

        var unlimited = new McpAccessPolicy(Map.of("github", Set.of("*")));
        store().access().updateMcpAccess(keyId, unlimited);
        assertThat(store().access().mcpAccessFor(keyId)).contains(unlimited);
    }
}
