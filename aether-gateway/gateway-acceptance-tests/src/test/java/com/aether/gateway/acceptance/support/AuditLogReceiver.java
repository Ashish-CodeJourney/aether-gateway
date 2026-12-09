package com.aether.gateway.acceptance.support;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A minimal OTLP/HTTP logs endpoint: the gateway under test exports its
 * audit records here, and scenarios read back the raw request bodies.
 */
public final class AuditLogReceiver {

    private static final List<String> BODIES = new CopyOnWriteArrayList<>();
    private static HttpServer server;

    private AuditLogReceiver() {
    }

    public static synchronized String start() throws IOException {
        if (server == null) {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/logs", exchange -> {
                BODIES.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            });
            server.start();
        }
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/logs";
    }

    public static synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    public static List<String> bodies() {
        return List.copyOf(BODIES);
    }
}
