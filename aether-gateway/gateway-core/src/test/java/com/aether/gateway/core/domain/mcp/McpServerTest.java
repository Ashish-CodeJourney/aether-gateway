package com.aether.gateway.core.domain.mcp;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpServerTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    private static McpServer server(String name, String url, String credentialEnv) {
        return new McpServer(name, url, credentialEnv, NOW);
    }

    @Test
    void acceptsALowercaseNameAnHttpsUrlAndAnEnvironmentVariableName() {
        McpServer server = server("github-tools", "https://mcp.example.com/mcp", "GITHUB_MCP_TOKEN");

        assertThat(server.credentialEnvName()).contains("GITHUB_MCP_TOKEN");
    }

    @Test
    void theCredentialIsOptional() {
        assertThat(server("docs", "https://mcp.example.com/mcp", null).credentialEnvName()).isEqualTo(Optional.empty());
        assertThat(server("docs", "https://mcp.example.com/mcp", " ").credentialEnvName()).isEqualTo(Optional.empty());
    }

    @Test
    void rejectsNamesThatCannotSitInAUrlPathSegment() {
        assertThatThrownBy(() -> server("Git Hub", "https://mcp.example.com", null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("name");
        assertThatThrownBy(() -> server("-lead", "https://mcp.example.com", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> server(null, "https://mcp.example.com", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> server("a".repeat(64), "https://mcp.example.com", null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(server("a".repeat(63), "https://mcp.example.com", null).name()).hasSize(63);
    }

    @Test
    void rejectsAnythingButAnAbsoluteHttpOrHttpsUrl() {
        assertThatThrownBy(() -> server("docs", "ftp://mcp.example.com", null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("url");
        assertThatThrownBy(() -> server("docs", "/relative", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> server("docs", "http://", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> server("docs", "not a url", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> server("docs", null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(server("docs", "http://mcp.example.com:8080/mcp", null).url()).isEqualTo("http://mcp.example.com:8080/mcp");
    }

    @Test
    void theCredentialMustBeAnEnvironmentVariableNameNeverAValue() {
        assertThatThrownBy(() -> server("docs", "https://mcp.example.com", "ghp_abc123secret"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("environment variable");
        assertThatThrownBy(() -> server("docs", "https://mcp.example.com", "1TOKEN")).isInstanceOf(IllegalArgumentException.class);
    }
}
