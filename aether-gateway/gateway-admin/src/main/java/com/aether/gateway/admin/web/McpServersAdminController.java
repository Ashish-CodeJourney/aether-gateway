package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.mcp.McpServer;
import com.aether.gateway.core.domain.mcp.McpToolCall;
import com.aether.gateway.core.port.McpServerRegistryPort;
import com.aether.gateway.core.port.McpToolCallLogPort;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.time.InstantSource;

@RestController
public class McpServersAdminController {

    private static final int MAX_TOOL_CALLS = 500;

    private final McpServerRegistryPort registry;
    private final McpToolCallLogPort toolCalls;
    private final McpUpstreamUrlCheck urlCheck;
    private final InstantSource clock;
    private final Scheduler virtualThreadScheduler;

    public McpServersAdminController(McpServerRegistryPort registry, McpToolCallLogPort toolCalls, McpUpstreamUrlCheck urlCheck,
                                     @Qualifier("gatewayClock") InstantSource gatewayClock, Scheduler virtualThreadScheduler) {
        this.registry = registry;
        this.toolCalls = toolCalls;
        this.urlCheck = urlCheck;
        this.clock = gatewayClock;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @PostMapping("/admin/mcp/servers")
    public Mono<ResponseEntity<Object>> register(@RequestBody McpServerDto request) {
        return Mono.fromCallable(() -> {
                    McpServer server = new McpServer(request.name(), request.url(), request.credentialEnv(), clock.instant());
                    urlCheck.check(server.name(), server.url());
                    return registry.register(server)
                            ? ResponseEntity.status(HttpStatus.CREATED).body((Object) toDto(server))
                            : problem(HttpStatus.CONFLICT, "conflict", "An MCP server named '" + server.name() + "' is already registered");
                })
                .subscribeOn(virtualThreadScheduler)
                .onErrorResume(IllegalArgumentException.class,
                        e -> Mono.just(problem(HttpStatus.BAD_REQUEST, "invalid_request", e.getMessage())));
    }

    @GetMapping("/admin/mcp/servers")
    public Mono<ResponseEntity<Object>> list() {
        return Mono.fromCallable(registry::list)
                .subscribeOn(virtualThreadScheduler)
                .map(servers -> ResponseEntity.ok((Object) servers.stream().map(McpServersAdminController::toDto).toList()));
    }

    @GetMapping("/admin/mcp/servers/{name}")
    public Mono<ResponseEntity<Object>> read(@PathVariable("name") String name) {
        return Mono.fromCallable(() -> registry.find(name))
                .subscribeOn(virtualThreadScheduler)
                .map(found -> found.<ResponseEntity<Object>>map(s -> ResponseEntity.ok(toDto(s)))
                        .orElseGet(() -> ResponseEntity.notFound().build()));
    }

    @DeleteMapping("/admin/mcp/servers/{name}")
    public Mono<ResponseEntity<Object>> delete(@PathVariable("name") String name) {
        return Mono.fromCallable(() -> registry.delete(name))
                .subscribeOn(virtualThreadScheduler)
                .map(deleted -> deleted ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build());
    }

    @GetMapping("/admin/mcp/tool-calls")
    public Mono<ResponseEntity<Object>> recentToolCalls(@RequestParam(name = "limit", defaultValue = "50") int limit) {
        return Mono.fromCallable(() -> toolCalls.recent(Math.clamp(limit, 1, MAX_TOOL_CALLS)))
                .subscribeOn(virtualThreadScheduler)
                .map(calls -> ResponseEntity.ok((Object) calls.stream().map(McpServersAdminController::toDto).toList()));
    }

    private static McpServerDto toDto(McpServer server) {
        return new McpServerDto(server.name(), server.url(), server.credentialEnv(), server.createdAt().toString());
    }

    private static McpToolCallDto toDto(McpToolCall call) {
        return new McpToolCallDto(call.id().toString(), call.apiKeyId(), call.server(), call.tool(), call.argumentsSha256(),
                call.durationMs(), call.outcome().wireName(), call.sessionId(), call.createdAt().toString());
    }

    private static ResponseEntity<Object> problem(HttpStatus status, String title, String detail) {
        return ResponseEntity.status(status).body(
                new ProblemDto("https://aether.dev/problems/" + title, title, status.value(), detail));
    }
}
