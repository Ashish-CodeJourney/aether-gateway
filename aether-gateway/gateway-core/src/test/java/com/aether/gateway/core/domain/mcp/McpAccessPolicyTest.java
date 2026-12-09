package com.aether.gateway.core.domain.mcp;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpAccessPolicyTest {

    @Test
    void aKeyWithNoGrantsMayUseNoServerAndNoTool() {
        assertThat(McpAccessPolicy.NONE.allowsServer("github")).isFalse();
        assertThat(McpAccessPolicy.NONE.allowsTool("github", "search")).isFalse();
    }

    @Test
    void namedToolsAreTheOnlyOnesAllowedOnAGrantedServer() {
        var policy = new McpAccessPolicy(Map.of("github", Set.of("search_issues", "get_issue")));

        assertThat(policy.allowsServer("github")).isTrue();
        assertThat(policy.allowsTool("github", "search_issues")).isTrue();
        assertThat(policy.allowsTool("github", "delete_repo")).isFalse();
        assertThat(policy.allowsServer("jira")).isFalse();
        assertThat(policy.allowsTool("jira", "search_issues")).isFalse();
    }

    @Test
    void theWildcardGrantsEveryToolOnThatServerOnly() {
        var policy = new McpAccessPolicy(Map.of("docs", Set.of("*"), "github", Set.of("get_issue")));

        assertThat(policy.allowsTool("docs", "anything")).isTrue();
        assertThat(policy.allowsTool("github", "anything")).isFalse();
    }

    @Test
    void aServerGrantedWithNoToolsCanBeReachedButNoToolCalled() {
        var policy = new McpAccessPolicy(Map.of("github", Set.of()));

        assertThat(policy.allowsServer("github")).isTrue();
        assertThat(policy.allowsTool("github", "search_issues")).isFalse();
    }

    @Test
    void isACopyThatLaterChangesToTheCallersCollectionsCannotWiden() {
        Set<String> tools = new HashSet<>(Set.of("get_issue"));
        Map<String, Set<String>> grants = new HashMap<>(Map.of("github", tools));
        var policy = new McpAccessPolicy(grants);

        tools.add("delete_repo");
        grants.put("jira", Set.of("*"));

        assertThat(policy.allowsTool("github", "delete_repo")).isFalse();
        assertThat(policy.allowsServer("jira")).isFalse();
    }

    @Test
    void rejectsBlankToolNamesAndInvalidServerNames() {
        assertThatThrownBy(() -> new McpAccessPolicy(Map.of("github", Set.of(" "))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tool");
        assertThatThrownBy(() -> new McpAccessPolicy(Map.of("Not Valid", Set.of("x"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("server");
    }

    @Test
    void toolNamesFollowTheMcpToolNameCharacterSet() {
        assertThat(new McpAccessPolicy(Map.of("github", Set.of("admin.tools-list_v2"))).allowsTool("github", "admin.tools-list_v2")).isTrue();
        assertThatThrownBy(() -> new McpAccessPolicy(Map.of("github", Set.of("a,b"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tool");
        assertThatThrownBy(() -> new McpAccessPolicy(Map.of("github", Set.of("x".repeat(129)))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aNullGrantMapIsNoAccess() {
        assertThat(new McpAccessPolicy(null)).isEqualTo(McpAccessPolicy.NONE);
    }

    @Test
    void aPolicyHasNoToolCallRateLimitUnlessOneIsSet() {
        var policy = new McpAccessPolicy(Map.of("github", Set.of("*")));

        assertThat(policy.toolCallsPerMinute()).isEmpty();
        assertThat(policy.withToolCallsPerMinute(30).toolCallsPerMinute()).hasValue(30);
        assertThat(policy.withToolCallsPerMinute(30).toolsByServer()).isEqualTo(policy.toolsByServer());
    }

    @Test
    void aToolCallRateLimitMustBePositive() {
        var policy = new McpAccessPolicy(Map.of());

        assertThatThrownBy(() -> policy.withToolCallsPerMinute(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tool_calls_per_minute");
    }
}
