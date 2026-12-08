package com.aether.gateway.router.policy;

import com.aether.gateway.core.domain.policy.PolicyEffect;
import com.aether.gateway.core.domain.policy.PolicyMatch;
import com.aether.gateway.core.domain.policy.PolicyRule;
import com.aether.gateway.core.domain.policy.PolicySet;
import org.yaml.snakeyaml.Yaml;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Issue #32: turns policies.yaml into a {@link PolicySet}, rejecting anything it does not understand. */
public final class PolicyYamlParser {

    private static final Set<String> RULE_KEYS = Set.of("id", "match", "action", "reason");
    private static final Set<String> MATCH_KEYS = Set.of("keyTags", "routeAlias", "routeAliasNotIn", "temperatureAbove");

    public PolicySet parse(String yamlText) {
        Object root = new Yaml().load(yamlText);
        if (root == null) {
            return PolicySet.EMPTY;
        }
        Map<?, ?> document = map(root, "policies.yaml");
        boolean dryRun = dryRun(document.get("mode"));
        Object rules = document.get("rules");
        List<PolicyRule> parsed = rules == null ? List.of() : list(rules, "rules").stream().map(this::rule).toList();
        return new PolicySet(parsed, dryRun);
    }

    private static boolean dryRun(Object mode) {
        if (mode == null || "enforce".equals(mode)) {
            return false;
        }
        if ("dry-run".equals(mode)) {
            return true;
        }
        throw new IllegalArgumentException("unknown policy mode '" + mode + "' (expected enforce or dry-run)");
    }

    private PolicyRule rule(Object raw) {
        Map<?, ?> rule = map(raw, "rule");
        String id = string(rule.get("id"), "id");
        rejectUnknownKeys(rule, RULE_KEYS, "rule '" + id + "'");
        Map<?, ?> match = rule.get("match") == null ? Map.of() : map(rule.get("match"), "match of rule '" + id + "'");
        rejectUnknownKeys(match, MATCH_KEYS, "match of rule '" + id + "'");
        return new PolicyRule(id,
                new PolicyMatch(strings(match.get("keyTags")), strings(match.get("routeAlias")), strings(match.get("routeAliasNotIn")),
                        number(match.get("temperatureAbove"), id)),
                effect(rule.get("action"), id),
                rule.get("reason") == null ? null : string(rule.get("reason"), "reason"));
    }

    private static PolicyEffect effect(Object action, String id) {
        String name = string(action, "action of rule '" + id + "'");
        try {
            return PolicyEffect.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("rule '" + id + "' has unknown action '" + name + "' (expected allow or deny)", e);
        }
    }

    private static void rejectUnknownKeys(Map<?, ?> map, Set<String> known, String where) {
        var unknown = map.keySet().stream().map(String::valueOf).filter(k -> !known.contains(k)).sorted().toList();
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException(where + " has unknown field(s) " + unknown + " (expected " + known.stream().sorted().toList() + ")");
        }
    }

    private static Set<String> strings(Object raw) {
        if (raw == null) {
            return Set.of();
        }
        if (raw instanceof Collection<?> values) {
            return values.stream().map(String::valueOf).collect(Collectors.toUnmodifiableSet());
        }
        return Set.of(String.valueOf(raw));
    }

    private static Double number(Object raw, String id) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        throw new IllegalArgumentException("temperatureAbove of rule '" + id + "' must be a number, got '" + raw + "'");
    }

    private static String string(Object raw, String what) {
        if (raw == null) {
            throw new IllegalArgumentException(what + " is required");
        }
        return String.valueOf(raw);
    }

    private static Map<?, ?> map(Object raw, String what) {
        if (raw instanceof Map<?, ?> m) {
            return m;
        }
        throw new IllegalArgumentException(what + " must be a mapping");
    }

    private static List<?> list(Object raw, String what) {
        if (raw instanceof List<?> l) {
            return l;
        }
        throw new IllegalArgumentException(what + " must be a list");
    }
}
