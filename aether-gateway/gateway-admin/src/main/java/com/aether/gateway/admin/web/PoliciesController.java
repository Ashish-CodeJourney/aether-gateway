package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.policy.ForcedParameters;
import com.aether.gateway.core.domain.policy.PolicyDecision;
import com.aether.gateway.core.domain.policy.PolicyMatch;
import com.aether.gateway.core.domain.policy.PolicySet;
import com.aether.gateway.core.domain.policy.PolicyRequest;
import com.aether.gateway.core.port.PolicyPort;
import com.aether.gateway.core.port.PolicyReloadUseCase;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Issue #32: hot-reloads policies.yaml and evaluates a sample request against the rules in force. */
@RestController
public class PoliciesController {

    private final PolicyReloadUseCase reloadUseCase;
    private final PolicyPort policies;
    private final Scheduler virtualThreadScheduler;

    public PoliciesController(PolicyReloadUseCase reloadUseCase, PolicyPort policies, Scheduler virtualThreadScheduler) {
        this.reloadUseCase = reloadUseCase;
        this.policies = policies;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @PostMapping("/admin/policies/reload")
    public Mono<ResponseEntity<Object>> reload() {
        return Mono.fromRunnable(reloadUseCase::reload)
                .subscribeOn(virtualThreadScheduler)
                .then(Mono.just(ResponseEntity.ok().<Object>build()))
                .onErrorResume(e -> e instanceof IllegalArgumentException || e instanceof UncheckedIOException,
                        e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST).<Object>body(e.getMessage())));
    }

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record PolicyTestResult(String decision, String ruleId, String reason, ForcedParameters forced, List<String> forcedBy) {
    }

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record PolicyRuleView(String id, String action, String reason, PolicyMatch match, ForcedParameters set) {
    }

    public record PoliciesView(String mode, Map<String, String> providerRegions, List<PolicyRuleView> rules) {
    }

    /** Issue #32: the rules in force, as loaded from policies.yaml, so operators can confirm what a reload picked up. */
    @GetMapping("/admin/policies")
    public PoliciesView list() {
        PolicySet current = policies.current();
        return new PoliciesView(current.dryRun() ? "dry-run" : "enforce", current.providerRegions(),
                current.rules().stream()
                        .map(rule -> new PolicyRuleView(rule.id(), rule.effect().name().toLowerCase(Locale.ROOT), rule.reason(), rule.match(),
                                rule.forced().isEmpty() ? null : rule.forced()))
                        .toList());
    }

    @GetMapping("/admin/policies/test")
    public PolicyTestResult test(
            @RequestParam(value = "keyTags", required = false) String keyTags,
            @RequestParam("routeAlias") String routeAlias,
            @RequestParam(value = "temperature", required = false) Double temperature,
            @RequestParam(value = "maxTokens", required = false) Integer maxTokens,
            @RequestParam(value = "topP", required = false) Double topP,
            @RequestParam(value = "providers", required = false) String providers,
            @RequestParam(value = "models", required = false) String models) {
        var request = new PolicyRequest(tags(keyTags), routeAlias, temperature, maxTokens, topP, tags(providers), tags(models));
        return switch (policies.current().evaluate(request)) {
            case PolicyDecision.Allowed allowed -> new PolicyTestResult("allow", null, null,
                    allowed.forced().isEmpty() ? null : allowed.forced(), allowed.forcedBy());
            case PolicyDecision.Denied denied -> new PolicyTestResult("deny", denied.ruleId(), denied.reason(), null, null);
            case PolicyDecision.WouldDeny wouldDeny -> new PolicyTestResult("would-deny", wouldDeny.ruleId(), wouldDeny.reason(), null, null);
        };
    }

    private static Set<String> tags(String keyTags) {
        if (keyTags == null || keyTags.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(keyTags.split(",")).map(String::strip).filter(t -> !t.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }
}
