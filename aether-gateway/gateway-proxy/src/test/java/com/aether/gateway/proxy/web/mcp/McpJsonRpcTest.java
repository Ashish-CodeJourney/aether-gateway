package com.aether.gateway.proxy.web.mcp;

import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class McpJsonRpcTest {

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String text(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    @Test
    void parsesAToolsCallRequestWithItsToolNameAndArguments() {
        var parsed = McpJsonRpc.parse(bytes("""
                {"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"get_issue","arguments":{"number":42}}}"""));

        assertThat(parsed).isInstanceOfSatisfying(McpJsonRpc.Message.class, m -> {
            assertThat(m.method()).isEqualTo("tools/call");
            assertThat(m.toolName()).contains("get_issue");
            assertThat(m.idJson()).isEqualTo("7");
            assertThat(m.arguments().get("number").asInt()).isEqualTo(42);
        });
    }

    @Test
    void aNotificationHasNoIdAndOtherMethodsHaveNoToolName() {
        var parsed = McpJsonRpc.parse(bytes("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"));

        assertThat(parsed).isInstanceOfSatisfying(McpJsonRpc.Message.class, m -> {
            assertThat(m.idJson()).isEqualTo("null");
            assertThat(m.toolName()).isEmpty();
        });
    }

    @Test
    void malformedJsonIsAParseError() {
        assertThat(McpJsonRpc.parse(bytes("{not json"))).isEqualTo(new McpJsonRpc.Invalid(-32700, "Parse error"));
    }

    @Test
    void batchesNonObjectsAndMissingMethodsAreInvalidRequests() {
        assertThat(McpJsonRpc.parse(bytes("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}]")))
                .isInstanceOfSatisfying(McpJsonRpc.Invalid.class, i -> assertThat(i.code()).isEqualTo(-32600));
        assertThat(McpJsonRpc.parse(bytes("\"ping\""))).isInstanceOf(McpJsonRpc.Invalid.class);
        assertThat(McpJsonRpc.parse(bytes("{\"jsonrpc\":\"2.0\",\"id\":1}"))).isInstanceOf(McpJsonRpc.Invalid.class);
    }

    @Test
    void aToolsCallWithoutAToolNameIsInvalidParams() {
        assertThat(McpJsonRpc.parse(bytes("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{}}")))
                .isInstanceOfSatisfying(McpJsonRpc.Invalid.class, i -> assertThat(i.code()).isEqualTo(-32602));
    }

    @Test
    void buildsAJsonRpcErrorEchoingTheRequestId() {
        assertThat(McpJsonRpc.error("\"abc\"", -32602, "Tool 'x' is not allowed"))
                .isEqualTo("{\"jsonrpc\":\"2.0\",\"id\":\"abc\",\"error\":{\"code\":-32602,\"message\":\"Tool 'x' is not allowed\"}}");
        assertThat(McpJsonRpc.error("null", -32700, "Parse error")).contains("\"id\":null");
    }

    @Test
    void filtersAJsonToolsListResultToTheAllowedTools() {
        byte[] filtered = McpJsonRpc.filterToolsList(bytes("""
                {"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"get_issue"},{"name":"delete_repo"}],"nextCursor":"c2"}}"""),
                false, Set.of("get_issue")::contains);

        assertThat(text(filtered))
                .contains("\"get_issue\"").doesNotContain("delete_repo").contains("\"nextCursor\":\"c2\"").contains("\"id\":2");
    }

    @Test
    void filtersToolsListResultsCarriedInSseEventsAndKeepsOtherEvents() {
        String sse = "event: message\nid: 1\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n"
                + "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"get_issue\"},{\"name\":\"delete_repo\"}]}}\n\n";

        String filtered = text(McpJsonRpc.filterToolsList(bytes(sse), true, Set.of("get_issue")::contains));

        assertThat(filtered).contains("notifications/progress").contains("get_issue").doesNotContain("delete_repo")
                .contains("event: message\nid: 1\n").endsWith("\n\n");
    }

    @Test
    void leavesAnErrorResponseOrUnparseableBodyUntouched() {
        byte[] error = bytes("{\"jsonrpc\":\"2.0\",\"id\":2,\"error\":{\"code\":-32603,\"message\":\"boom\"}}");
        byte[] garbage = bytes("<html>");

        assertThat(McpJsonRpc.filterToolsList(error, false, t -> false)).isEqualTo(error);
        assertThat(McpJsonRpc.filterToolsList(garbage, false, t -> false)).isEqualTo(garbage);
    }

    @Test
    void classifiesAToolCallResponse() {
        assertThat(McpJsonRpc.outcomeOf(bytes("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[]}}"), false))
                .isEqualTo(McpCallOutcome.OK);
        assertThat(McpJsonRpc.outcomeOf(bytes("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[],\"isError\":true}}"), false))
                .isEqualTo(McpCallOutcome.TOOL_ERROR);
        assertThat(McpJsonRpc.outcomeOf(bytes("{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32602,\"message\":\"x\"}}"), false))
                .isEqualTo(McpCallOutcome.TOOL_ERROR);
        assertThat(McpJsonRpc.outcomeOf(bytes("nope"), false)).isEqualTo(McpCallOutcome.UPSTREAM_ERROR);
        assertThat(McpJsonRpc.outcomeOf(bytes(
                "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"isError\":true}}\n\n"),
                true)).isEqualTo(McpCallOutcome.TOOL_ERROR);
    }

    @Test
    void hashesArgumentsCanonicallySoKeyOrderDoesNotMatter() {
        var first = (McpJsonRpc.Message) McpJsonRpc.parse(bytes(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"t\",\"arguments\":{\"a\":1,\"b\":{\"y\":2,\"x\":1}}}}"));
        var second = (McpJsonRpc.Message) McpJsonRpc.parse(bytes(
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"arguments\":{\"b\":{\"x\":1,\"y\":2},\"a\":1},\"name\":\"t\"}}"));
        var different = (McpJsonRpc.Message) McpJsonRpc.parse(bytes(
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"t\",\"arguments\":{\"a\":2}}}"));

        assertThat(McpJsonRpc.argumentsSha256(first.arguments())).hasSize(64).matches("[0-9a-f]+")
                .isEqualTo(McpJsonRpc.argumentsSha256(second.arguments()))
                .isNotEqualTo(McpJsonRpc.argumentsSha256(different.arguments()));
    }
}
