package com.aether.gateway.proxy.web.mcp;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class StubMcpServer implements AutoCloseable {

    record Received(String method, Map<String, String> headers, String body) {
        String header(String name) {
            return headers.get(name.toLowerCase());
        }
    }

    private static final Pattern METHOD = Pattern.compile("\"method\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*(\"[^\"]*\"|\\d+)");
    private static final Pattern TOOL = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"");
    private static final String TOOLS = "[{\"name\":\"get_issue\",\"inputSchema\":{\"type\":\"object\"}},"
            + "{\"name\":\"search_issues\",\"inputSchema\":{\"type\":\"object\"}},"
            + "{\"name\":\"delete_repo\",\"inputSchema\":{\"type\":\"object\"}}]";

    private final HttpServer server;
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final boolean streaming;

    private StubMcpServer(boolean streaming) throws IOException {
        this.streaming = streaming;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", this::handle);
        server.start();
    }

    static StubMcpServer json() throws IOException {
        return new StubMcpServer(false);
    }

    static StubMcpServer sse() throws IOException {
        return new StubMcpServer(true);
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    List<Received> received() {
        return List.copyOf(received);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        received.add(new Received(exchange.getRequestMethod(), lowercased(exchange.getRequestHeaders()), body));
        if (exchange.getRequestMethod().equals("DELETE")) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }
        String method = first(METHOD, body);
        String id = first(ID, body);
        if (id == null) {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }
        String result = switch (method) {
            case "initialize" -> "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"stub\",\"version\":\"1\"}}";
            case "tools/list" -> "{\"tools\":" + TOOLS + "}";
            case "tools/call" -> toolResult(body);
            default -> "{}";
        };
        String response = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + result + "}";
        if (method.equals("initialize")) {
            exchange.getResponseHeaders().add("Mcp-Session-Id", "upstream-session-1");
        }
        if (streaming) {
            send(exchange, "text/event-stream",
                    "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{\"progress\":1}}\n\n"
                            + "event: message\ndata: " + response + "\n\n");
        } else {
            send(exchange, "application/json", response);
        }
    }

    private static final Pattern TEXT_ARGUMENT = Pattern.compile("\"text\"\\s*:\\s*\"([^\"]*)\"");

    private static String toolResult(String body) {
        if (body.contains("\"name\":\"echo\"")) {
            String text = first(TEXT_ARGUMENT, body);
            return "{\"content\":[{\"type\":\"text\",\"text\":\"you said " + text + "; owner ops@example.org\"}],\"isError\":false}";
        }
        if (body.contains("\"name\":\"big\"")) {
            return "{\"content\":[{\"type\":\"text\",\"text\":\"" + "x".repeat(64 * 1024) + "\"}],\"isError\":false}";
        }
        String tool = TOOL.matcher(body).results().map(m -> m.group(1)).filter(n -> !n.equals("tools/call")).findFirst().orElse("");
        boolean failed = body.contains("\"fail\":true");
        return "{\"content\":[{\"type\":\"text\",\"text\":\"ran " + tool + "\"}],\"isError\":" + failed + "}";
    }

    private static void send(HttpExchange exchange, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String first(Pattern pattern, String body) {
        Matcher matcher = pattern.matcher(body);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static Map<String, String> lowercased(Headers headers) {
        return headers.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(e -> e.getKey().toLowerCase(), e -> String.join(",", e.getValue())));
    }
}
