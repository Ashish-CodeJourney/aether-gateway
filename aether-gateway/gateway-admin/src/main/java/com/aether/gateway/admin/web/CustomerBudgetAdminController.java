package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.CustomerBudgetStorePort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Issue #109: a key's monthly dollar budgets per end customer. The default
 * applies to every customer without an override; PUT replaces both.
 */
@RestController
public class CustomerBudgetAdminController {

    public record CustomerBudgetsDto(BigDecimal defaultMonthlyUsd, Map<String, BigDecimal> overrides) {
    }

    private final CustomerBudgetStorePort store;
    private final ApiKeyAdminPort apiKeyAdminPort;
    private final Scheduler virtualThreadScheduler;

    public CustomerBudgetAdminController(CustomerBudgetStorePort store, ApiKeyAdminPort apiKeyAdminPort, Scheduler virtualThreadScheduler) {
        this.store = store;
        this.apiKeyAdminPort = apiKeyAdminPort;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/api-keys/{id}/customer-budgets")
    public Mono<ResponseEntity<Object>> budgets(@PathVariable("id") String id) {
        return Mono.fromCallable(() -> existingKey(id).map(store::find))
                .subscribeOn(virtualThreadScheduler)
                .map(CustomerBudgetAdminController::respond)
                .onErrorResume(IllegalArgumentException.class, CustomerBudgetAdminController::badRequest);
    }

    @PutMapping("/admin/api-keys/{id}/customer-budgets")
    public Mono<ResponseEntity<Object>> update(@PathVariable("id") String id, @RequestBody CustomerBudgetsDto request) {
        return Mono.fromCallable(() -> {
                    CustomerBudgets budgets = new CustomerBudgets(request.defaultMonthlyUsd(), request.overrides());
                    return existingKey(id).map(keyId -> {
                        store.save(keyId, budgets);
                        return budgets;
                    });
                })
                .subscribeOn(virtualThreadScheduler)
                .map(CustomerBudgetAdminController::respond)
                .onErrorResume(IllegalArgumentException.class, CustomerBudgetAdminController::badRequest);
    }

    private Optional<String> existingKey(String id) {
        String keyId = UUID.fromString(id).toString();
        return apiKeyAdminPort.list().stream().map(ApiKeySummary::id).filter(keyId::equals).findFirst();
    }

    private static ResponseEntity<Object> respond(Optional<CustomerBudgets> budgets) {
        return budgets.map(found -> ResponseEntity.ok((Object) new CustomerBudgetsDto(found.defaultMonthlyUsd(), found.overrides())))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private static Mono<ResponseEntity<Object>> badRequest(IllegalArgumentException e) {
        return Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST).body((Object) new ProblemDto(
                "https://aether.dev/problems/invalid_request", "invalid_request", HttpStatus.BAD_REQUEST.value(), e.getMessage())));
    }
}
