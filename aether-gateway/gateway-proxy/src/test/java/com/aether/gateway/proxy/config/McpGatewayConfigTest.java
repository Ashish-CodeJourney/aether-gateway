package com.aether.gateway.proxy.config;

import com.aether.gateway.admin.web.McpUpstreamUrlCheck;
import com.aether.gateway.proxy.web.mcp.McpProxySettings;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpGatewayConfigTest {

    private final McpGatewayConfig config = new McpGatewayConfig();

    @Test
    void privateAddressesAreRejectedUnlessTheOperatorAllowsTheHost() {
        McpUpstreamUrlCheck strict = config.mcpUpstreamUrlCheck("");

        assertThatThrownBy(() -> strict.check("tools", "http://127.0.0.1:9000/mcp"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not allowed");
    }

    @Test
    void anOperatorAllowedInternalHostIsAcceptedAndOthersStillRejected() {
        McpUpstreamUrlCheck check = config.mcpUpstreamUrlCheck(" 127.0.0.1 , mcp.internal ");

        assertThatCode(() -> check.check("tools", "http://127.0.0.1:9000/mcp")).doesNotThrowAnyException();
        assertThatCode(() -> check.check("tools", "http://MCP.internal/mcp")).doesNotThrowAnyException();
        assertThatThrownBy(() -> check.check("tools", "http://10.0.0.5/mcp")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void proxySettingsComeFromProperties() {
        assertThat(config.mcpProxySettings(2048, true)).isEqualTo(new McpProxySettings(2048, true));
    }
}
