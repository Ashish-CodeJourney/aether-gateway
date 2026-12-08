package com.aether.gateway.core.domain.policy;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Issue #32: an ordered list of rules; the first rule that matches decides.
 * A request no rule matches is allowed. In dry-run mode a matching deny
 * rule is reported but not enforced.
 */
public record PolicySet(List<PolicyRule> rules, boolean dryRun) {

    public static final PolicySet EMPTY = new PolicySet(List.of(), false);

    public PolicySet {
        rules = List.copyOf(rules);
        Set<String> seen = new HashSet<>();
        rules.stream()
                .map(PolicyRule::id)
                .filter(id -> !seen.add(id))
                .findFirst()
                .ifPresent(id -> {
                    throw new IllegalArgumentException("duplicate policy rule id '" + id + "'");
                });
    }

    public PolicyDecision evaluate(PolicyRequest request) {
        return rules.stream()
                .filter(rule -> rule.match().matches(request))
                .findFirst()
                .map(this::decisionFor)
                .orElseGet(PolicyDecision.Allowed::new);
    }

    private PolicyDecision decisionFor(PolicyRule rule) {
        if (rule.effect() == PolicyEffect.ALLOW) {
            return new PolicyDecision.Allowed();
        }
        return dryRun ? new PolicyDecision.WouldDeny(rule.id(), rule.reason()) : new PolicyDecision.Denied(rule.id(), rule.reason());
    }
}
