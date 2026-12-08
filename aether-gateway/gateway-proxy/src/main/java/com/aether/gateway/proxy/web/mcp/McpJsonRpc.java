package com.aether.gateway.proxy.web.mcp;

import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import com.aether.gateway.proxy.web.ToolArgumentsCanonicalizer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class McpJsonRpc {

    public static final String TOOLS_CALL = "tools/call";
    public static final String TOOLS_LIST = "tools/list";
    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int INVALID_PARAMS = -32602;
    public static final int INTERNAL_ERROR = -32603;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ToolArgumentsCanonicalizer CANONICALIZER = new ToolArgumentsCanonicalizer();
    private static final String DATA = "data:";

    public sealed interface Parsed {
    }

    public record Message(String idJson, String method, Optional<String> toolName, JsonNode arguments) implements Parsed {
    }

    public record Invalid(int code, String message) implements Parsed {
    }

    private McpJsonRpc() {
    }

    public static Parsed parse(byte[] body) {
        return readTree(new String(body, StandardCharsets.UTF_8))
                .<Parsed>map(McpJsonRpc::toMessage)
                .orElseGet(() -> new Invalid(PARSE_ERROR, "Parse error"));
    }

    private static Parsed toMessage(JsonNode node) {
        if (!node.isObject()) {
            return new Invalid(INVALID_REQUEST, "Invalid Request: the body must be a single JSON-RPC object; batches are not supported");
        }
        JsonNode method = node.path("method");
        if (!method.isString()) {
            return new Invalid(INVALID_REQUEST, "Invalid Request: method is required");
        }
        String idJson = node.has("id") ? JSON.writeValueAsString(node.get("id")) : "null";
        JsonNode params = node.path("params");
        JsonNode name = params.path("name");
        if (TOOLS_CALL.equals(method.asString()) && !name.isString()) {
            return new Invalid(INVALID_PARAMS, "Invalid params: tools/call requires params.name");
        }
        return new Message(idJson, method.asString(), name.isString() ? Optional.of(name.asString()) : Optional.empty(),
                params.path("arguments"));
    }

    public static String error(String idJson, int code, String message) {
        ObjectNode error = JsonNodeFactory.instance.objectNode().put("code", code).put("message", message);
        ObjectNode envelope = JsonNodeFactory.instance.objectNode().put("jsonrpc", "2.0");
        envelope.set("id", readTree(idJson).orElse(JsonNodeFactory.instance.nullNode()));
        envelope.set("error", error);
        return JSON.writeValueAsString(envelope);
    }

    public static byte[] filterToolsList(byte[] body, boolean sse, Predicate<String> allowedTool) {
        String text = new String(body, StandardCharsets.UTF_8);
        if (!sse) {
            return filteredToolsJson(text, allowedTool).map(s -> s.getBytes(StandardCharsets.UTF_8)).orElse(body);
        }
        return Arrays.stream(normalized(text).split("\n\n", -1))
                .map(event -> filterEvent(event, allowedTool))
                .collect(Collectors.joining("\n\n"))
                .getBytes(StandardCharsets.UTF_8);
    }

    public static McpCallOutcome outcomeOf(byte[] body, boolean sse) {
        String text = new String(body, StandardCharsets.UTF_8);
        Stream<String> payloads = sse
                ? Arrays.stream(normalized(text).split("\n\n")).map(McpJsonRpc::dataOf).flatMap(Optional::stream)
                : Stream.of(text);
        List<JsonNode> responses = payloads.map(McpJsonRpc::readTree).flatMap(Optional::stream)
                .filter(n -> n.has("result") || n.has("error"))
                .toList();
        return responses.isEmpty() ? McpCallOutcome.UPSTREAM_ERROR : outcomeOfResponse(responses.getLast());
    }

    public static String argumentsSha256(JsonNode arguments) {
        String json = arguments == null || arguments.isMissingNode() || arguments.isNull() ? "{}" : JSON.writeValueAsString(arguments);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(CANONICALIZER.apply(json).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private static McpCallOutcome outcomeOfResponse(JsonNode response) {
        if (response.has("error") || response.path("result").path("isError").asBoolean(false)) {
            return McpCallOutcome.TOOL_ERROR;
        }
        return McpCallOutcome.OK;
    }

    private static String filterEvent(String event, Predicate<String> allowedTool) {
        return dataOf(event)
                .flatMap(payload -> filteredToolsJson(payload, allowedTool))
                .map(filtered -> Stream.concat(
                                Arrays.stream(event.split("\n")).filter(line -> !line.startsWith(DATA)),
                                Stream.of(DATA + " " + filtered))
                        .collect(Collectors.joining("\n")))
                .orElse(event);
    }

    private static Optional<String> dataOf(String event) {
        List<String> data = Arrays.stream(event.split("\n"))
                .filter(line -> line.startsWith(DATA))
                .map(line -> line.substring(DATA.length()))
                .map(value -> value.startsWith(" ") ? value.substring(1) : value)
                .toList();
        return data.isEmpty() ? Optional.empty() : Optional.of(String.join("\n", data));
    }

    private static Optional<String> filteredToolsJson(String json, Predicate<String> allowedTool) {
        return readTree(json)
                .filter(node -> node.isObject() && node.path("result").path("tools").isArray())
                .map(node -> {
                    ObjectNode copy = (ObjectNode) node.deepCopy();
                    ArrayNode kept = JsonNodeFactory.instance.arrayNode();
                    copy.path("result").path("tools").values().stream()
                            .filter(tool -> allowedTool.test(tool.path("name").asString("")))
                            .forEach(kept::add);
                    ((ObjectNode) copy.get("result")).set("tools", kept);
                    return JSON.writeValueAsString(copy);
                });
    }

    private static String normalized(String text) {
        return text.replace("\r\n", "\n");
    }

    private static Optional<JsonNode> readTree(String json) {
        try {
            return Optional.of(JSON.readTree(json)).filter(node -> !node.isMissingNode());
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }
}
