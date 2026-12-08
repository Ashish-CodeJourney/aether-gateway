package com.aether.gateway.registry;

import com.aether.gateway.core.domain.mcp.McpServer;
import com.aether.gateway.core.port.McpServerRegistryPort;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class McpServerRegistryContract {

    private static final Instant REGISTERED_AT = Instant.parse("2026-12-01T09:30:00Z");

    protected abstract McpServerRegistryPort registry();

    private static McpServer server(String name, String credentialEnv) {
        return new McpServer(name, "https://" + name + ".mcp.example.com/mcp", credentialEnv, REGISTERED_AT);
    }

    @Test
    void aRegisteredServerCanBeFoundByName() {
        McpServer github = server("github", "GITHUB_MCP_TOKEN");

        assertThat(registry().register(github)).isTrue();

        assertThat(registry().find("github")).contains(github);
    }

    @Test
    void aServerWithoutACredentialRoundTrips() {
        McpServer docs = server("docs", null);

        registry().register(docs);

        assertThat(registry().find("docs")).contains(docs);
    }

    @Test
    void aNameCanOnlyBeRegisteredOnce() {
        registry().register(server("github", "GITHUB_MCP_TOKEN"));

        assertThat(registry().register(server("github", "OTHER_TOKEN"))).isFalse();

        assertThat(registry().find("github")).map(McpServer::credentialEnv).contains("GITHUB_MCP_TOKEN");
    }

    @Test
    void listsEveryServerByName() {
        registry().register(server("zeta", null));
        registry().register(server("alpha", null));

        assertThat(registry().list()).extracting(McpServer::name).containsExactly("alpha", "zeta");
    }

    @Test
    void aDeletedServerIsGoneAndItsNameIsFreeAgain() {
        registry().register(server("github", null));

        assertThat(registry().delete("github")).isTrue();

        assertThat(registry().find("github")).isEmpty();
        assertThat(registry().delete("github")).isFalse();
        assertThat(registry().register(server("github", null))).isTrue();
    }

    @Test
    void anUnknownServerIsNotFound() {
        assertThat(registry().find("nope")).isEmpty();
    }
}
