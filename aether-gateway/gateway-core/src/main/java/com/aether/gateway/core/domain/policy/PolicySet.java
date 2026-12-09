package com.aether.gateway.core.domain.policy;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Issue #32: an ordered list of rules. The first allow or deny rule that
 * matches decides; force rules that match before it set request parameters
 * (the earliest force rule wins per parameter). A request no allow or deny
 * rule matches is allowed. In dry-run mode a matching deny rule is
 * reported but not enforced, and force rules change nothing.
 * {@code providerRegions} maps provider IDs to the region they run in.
 */
public record PolicySet(List<PolicyRule> rules, boolean dryRun, Map<String, String> providerRegions) {

    public static final PolicySet EMPTY = new PolicySet(List.of(), false);

    public PolicySet {
        rules = List.copyOf(rules);
        providerRegions = providerRegions == null ? Map.of() : Map.copyOf(providerRegions);
        Set<String> seen = new HashSet<>();
        rules.stream()
                .map(PolicyRule::id)
                .filter(id -> !seen.add(id))
                .findFirst()
                .ifPresent(id -> {
                    throw new IllegalArgumentException("duplicate policy rule id '" + id + "'");
                });
    }

    public PolicySet(List<PolicyRule> rules, boolean dryRun) {
        this(rules, dryRun, Map.of());
    }

    public PolicyDecision evaluate(PolicyRequest request) {
        List<PolicyRule> matching = rules.stream().filter(rule -> rule.match().matches(request, providerRegions::get)).toList();
        int deciding = indexOfFirstDecidingRule(matching);
        if (deciding >= 0 && matching.get(deciding).effect() == PolicyEffect.DENY) {
            PolicyRule rule = matching.get(deciding);
            return dryRun ? new PolicyDecision.WouldDeny(rule.id(), rule.reason()) : new PolicyDecision.Denied(rule.id(), rule.reason());
        }
        if (dryRun) {
            return new PolicyDecision.Allowed();
        }
        List<PolicyRule> forcing = deciding >= 0 ? matching.subList(0, deciding) : matching;
        ForcedParameters forced = forcing.stream().map(PolicyRule::forced).reduce(ForcedParameters.NONE, ForcedParameters::orElse);
        return new PolicyDecision.Allowed(forced, forcing.stream().map(PolicyRule::id).toList());
    }

    private static int indexOfFirstDecidingRule(List<PolicyRule> matching) {
        for (int i = 0; i < matching.size(); i++) {
            if (matching.get(i).effect() != PolicyEffect.FORCE) {
                return i;
            }
        }
        return -1;
    }
}
