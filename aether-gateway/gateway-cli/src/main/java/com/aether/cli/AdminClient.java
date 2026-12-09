package com.aether.cli;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.NullNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public final class AdminClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String baseUrl;
    private final String adminToken;

    public AdminClient(String baseUrl, String adminToken) {
        this.baseUrl = baseUrl;
        this.adminToken = adminToken;
    }

    public JsonNode get(String pathAndQuery) {
        return send(request(pathAndQuery).GET());
    }

    public JsonNode post(String path, JsonNode body) {
        return send(request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.compact(body))));
    }

    public JsonNode put(String path, JsonNode body) {
        return send(request(path).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(Json.compact(body))));
    }

    public JsonNode delete(String path) {
        return send(request(path).DELETE());
    }

    private HttpRequest.Builder request(String pathAndQuery) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + pathAndQuery))
                .timeout(TIMEOUT)
                .header("Accept", "application/json");
        return adminToken == null ? builder : builder.header("X-Aether-Admin-Key", adminToken);
    }

    private JsonNode send(HttpRequest.Builder builder) {
        HttpRequest request = builder.build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return interpret(response.statusCode(), response.body(), request.uri().getPath());
        } catch (IOException e) {
            throw new CliException("UNREACHABLE", "Cannot reach the gateway at " + baseUrl + " (" + describe(e) + ")",
                    "Check the gateway is running and AETHER_URL / --url points at it", CliException.TEMPORARY_FAILURE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CliException("INTERRUPTED", "Interrupted", "Re-run the command", CliException.TEMPORARY_FAILURE);
        }
    }

    static JsonNode interpret(int status, String body, String path) {
        if (status >= 200 && status < 300) {
            return body == null || body.isBlank() ? NullNode.getInstance() : Json.parse(body);
        }
        throw failure(status, body == null ? "" : body.strip(), path);
    }

    private static CliException failure(int status, String body, String path) {
        String detail = body.isEmpty() ? "" : ": " + body;
        return switch (status) {
            case 401, 403 -> new CliException("UNAUTHORIZED", "The gateway rejected the admin key (HTTP " + status + ")",
                    "Check AETHER_ADMIN_TOKEN matches the gateway's AETHER_ADMIN_API_KEY", CliException.NO_PERMISSION);
            case 404 -> new CliException("NOT_FOUND", "Not found: " + path,
                    "Check the identifier, e.g. with `aether keys list`", CliException.DOMAIN_FAILURE);
            case 400 -> new CliException("BAD_REQUEST", "The gateway rejected the request" + detail,
                    "Correct the request and retry", CliException.DOMAIN_FAILURE);
            default -> status >= 500
                    ? new CliException("SERVER_ERROR", "The gateway failed with HTTP " + status + detail,
                    "Retry shortly; check the gateway logs if it persists", CliException.TEMPORARY_FAILURE)
                    : new CliException("HTTP_ERROR", "Unexpected HTTP " + status + detail,
                    "Check the gateway version matches this CLI", CliException.DOMAIN_FAILURE);
        };
    }

    private static String describe(IOException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
