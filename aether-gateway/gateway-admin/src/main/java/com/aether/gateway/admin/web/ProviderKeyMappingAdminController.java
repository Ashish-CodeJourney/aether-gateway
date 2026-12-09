package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.credentials.ProviderCredentialSummary;
import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
import com.aether.gateway.core.domain.credentials.ProviderKeyMappings;
import com.aether.gateway.core.port.ApiKeyAdminPort;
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
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Issue #115: "bring your own provider key". Maps routing.yaml provider
 * names to stored provider credentials for one API key; only names are
 * exchanged, never secrets. An empty map clears the mapping.
 */
@RestController
public class ProviderKeyMappingAdminController {

    public record ProviderKeyMappingDto(Map<String, String> providers) {
    }

    private final ProviderKeyMappings mappings;
    private final ProviderCredentialVault vault;
    private final ApiKeyAdminPort apiKeyAdminPort;
    private final Scheduler virtualThreadScheduler;

    public ProviderKeyMappingAdminController(ProviderKeyMappings mappings, ProviderCredentialVault vault,
                                             ApiKeyAdminPort apiKeyAdminPort, Scheduler virtualThreadScheduler) {
        this.mappings = mappings;
        this.vault = vault;
        this.apiKeyAdminPort = apiKeyAdminPort;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/api-keys/{id}/provider-credentials")
    public Mono<ResponseEntity<Object>> mapping(@PathVariable("id") String id) {
        return Mono.fromCallable(() -> existingKey(id).map(mappings::find))
                .subscribeOn(virtualThreadScheduler)
                .map(ProviderKeyMappingAdminController::respond)
                .onErrorResume(IllegalArgumentException.class, ProviderKeyMappingAdminController::badRequest);
    }

    @PutMapping("/admin/api-keys/{id}/provider-credentials")
    public Mono<ResponseEntity<Object>> update(@PathVariable("id") String id, @RequestBody ProviderKeyMappingDto request) {
        return Mono.fromCallable(() -> {
                    Map<String, String> requested = request.providers() == null ? Map.of() : Map.copyOf(request.providers());
                    return existingKey(id).map(keyId -> {
                        requireStored(requested);
                        mappings.replace(keyId, requested);
                        return mappings.find(keyId);
                    });
                })
                .subscribeOn(virtualThreadScheduler)
                .map(ProviderKeyMappingAdminController::respond)
                .onErrorResume(IllegalArgumentException.class, ProviderKeyMappingAdminController::badRequest);
    }

    private void requireStored(Map<String, String> requested) {
        Set<String> stored = vault.list().stream().map(ProviderCredentialSummary::name).collect(Collectors.toSet());
        requested.values().stream().filter(name -> !stored.contains(name)).findFirst().ifPresent(missing -> {
            throw new IllegalArgumentException("No stored provider credential is named '" + missing
                    + "'; create it with POST /admin/provider-credentials first");
        });
    }

    private Optional<String> existingKey(String id) {
        String keyId = UUID.fromString(id).toString();
        return apiKeyAdminPort.list().stream().map(ApiKeySummary::id).filter(keyId::equals).findFirst();
    }

    private static ResponseEntity<Object> respond(Optional<Map<String, String>> mapping) {
        return mapping.map(found -> ResponseEntity.ok((Object) new ProviderKeyMappingDto(found)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private static Mono<ResponseEntity<Object>> badRequest(IllegalArgumentException e) {
        return Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST).body((Object) new ProblemDto(
                "https://aether.dev/problems/invalid_request", "invalid_request", HttpStatus.BAD_REQUEST.value(), e.getMessage())));
    }
}
