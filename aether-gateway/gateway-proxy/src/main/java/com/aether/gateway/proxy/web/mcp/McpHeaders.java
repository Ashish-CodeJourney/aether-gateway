package com.aether.gateway.proxy.web.mcp;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

final class McpHeaders {

    static final String SESSION = "Mcp-Session-Id";
    static final String NAME = "Mcp-Name";
    static final String METHOD = "Mcp-Method";

    private static final List<String> FORWARDED = List.of(
            HttpHeaders.ACCEPT, SESSION, "MCP-Protocol-Version", METHOD, NAME, "Last-Event-ID");
    private static final String PARAM_PREFIX = "mcp-param-";
    private static final String BASE64_PREFIX = "=?base64?";
    private static final String BASE64_SUFFIX = "?=";

    private McpHeaders() {
    }

    static void forwardRequestHeaders(HttpHeaders incoming, HttpHeaders outgoing, Optional<String> credential) {
        FORWARDED.forEach(name -> Optional.ofNullable(incoming.get(name)).ifPresent(values -> outgoing.put(name, List.copyOf(values))));
        incoming.headerNames().stream()
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(PARAM_PREFIX))
                .forEach(name -> outgoing.put(name, List.copyOf(incoming.getOrEmpty(name))));
        outgoing.setContentType(MediaType.APPLICATION_JSON);
        credential.ifPresent(outgoing::setBearerAuth);
    }

    static void relayResponseHeaders(HttpHeaders upstream, HttpHeaders outgoing) {
        Optional.ofNullable(upstream.getContentType()).ifPresent(outgoing::setContentType);
        Optional.ofNullable(upstream.getFirst(SESSION)).ifPresent(value -> outgoing.set(SESSION, value));
        Optional.ofNullable(upstream.getContentType())
                .filter(MediaType.TEXT_EVENT_STREAM::isCompatibleWith)
                .ifPresent(sse -> outgoing.set("X-Accel-Buffering", "no"));
    }

    static Optional<String> mismatch(HttpHeaders headers, McpJsonRpc.Message message) {
        Optional<String> methodHeader = Optional.ofNullable(headers.getFirst(METHOD));
        if (methodHeader.isPresent() && !methodHeader.get().equals(message.method())) {
            return Optional.of("Header mismatch: Mcp-Method '" + methodHeader.get() + "' does not match the body method '"
                    + message.method() + "'");
        }
        return Optional.ofNullable(headers.getFirst(NAME))
                .map(McpHeaders::decoded)
                .filter(name -> message.toolName().filter(name::equals).isEmpty())
                .filter(name -> McpJsonRpc.TOOLS_CALL.equals(message.method()))
                .map(name -> "Header mismatch: Mcp-Name '" + name + "' does not match the body tool name '"
                        + message.toolName().orElse("") + "'");
    }

    private static String decoded(String value) {
        if (value.startsWith(BASE64_PREFIX) && value.endsWith(BASE64_SUFFIX)) {
            try {
                return new String(Base64.getDecoder().decode(
                        value.substring(BASE64_PREFIX.length(), value.length() - BASE64_SUFFIX.length())), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return value;
            }
        }
        return value;
    }
}
