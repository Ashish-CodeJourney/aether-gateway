package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.mcp.McpAccessPolicy;
import com.aether.gateway.core.port.McpAccessPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

@RestController
public class McpAccessAdminController {

    private final McpAccessPort access;
    private final Scheduler virtualThreadScheduler;

    public McpAccessAdminController(McpAccessPort access, Scheduler virtualThreadScheduler) {
        this.access = access;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/api-keys/{id}/mcp-access")
    public Mono<ResponseEntity<Object>> read(@PathVariable("id") String id) {
        return Mono.fromCallable(() -> access.mcpAccessFor(id))
                .subscribeOn(virtualThreadScheduler)
                .map(McpAccessAdminController::toResponse);
    }

    @PutMapping("/admin/api-keys/{id}/mcp-access")
    public Mono<ResponseEntity<Object>> update(@PathVariable("id") String id, @RequestBody McpAccessDto request) {
        return Mono.fromCallable(() -> {
                    McpAccessPolicy policy = toPolicy(request);
                    return access.updateMcpAccess(id, policy) ? Optional.of(policy) : Optional.<McpAccessPolicy>empty();
                })
                .subscribeOn(virtualThreadScheduler)
                .map(McpAccessAdminController::toResponse)
                .onErrorResume(IllegalArgumentException.class, e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body((Object) new ProblemDto("https://aether.dev/problems/invalid_request", "invalid_request",
                                HttpStatus.BAD_REQUEST.value(), e.getMessage()))));
    }

    private static McpAccessPolicy toPolicy(McpAccessDto request) {
        if (request.servers() == null) {
            throw new IllegalArgumentException("servers is required: a map of server name to the tool names the key may call ('*' for all)");
        }
        Map<String, Set<String>> grants = request.servers().entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
                        e -> e.getValue() == null ? Set.of() : Set.copyOf(e.getValue())));
        McpAccessPolicy policy = new McpAccessPolicy(grants);
        return request.toolCallsPerMinute() == null ? policy : policy.withToolCallsPerMinute(request.toolCallsPerMinute());
    }

    private static ResponseEntity<Object> toResponse(Optional<McpAccessPolicy> policy) {
        return policy.<ResponseEntity<Object>>map(p -> ResponseEntity.ok(toDto(p)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private static McpAccessDto toDto(McpAccessPolicy policy) {
        return new McpAccessDto(policy.toolsByServer().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().stream().sorted().toList(), (a, b) -> a, TreeMap::new)),
                policy.toolCallsPerMinute().isPresent() ? policy.toolCallsPerMinute().getAsInt() : null);
    }
}
