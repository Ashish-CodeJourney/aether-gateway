package com.aether.gateway.router.policy;

import com.aether.gateway.core.domain.policy.ForcedParameters;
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

    private static final Set<String> DOCUMENT_KEYS = Set.of("mode", "providerRegions", "rules");
    private static final Set<String> RULE_KEYS = Set.of("id", "match", "action", "reason", "set");
    private static final Set<String> MATCH_KEYS = Set.of("keyTags", "routeAlias", "routeAliasNotIn", "temperatureAbove",
            "maxTokensAbove", "topPAbove", "model", "provider", "providerNotIn", "region", "regionNotIn");
    private static final Set<String> SET_KEYS = Set.of("temperature", "max_tokens", "top_p");

    public PolicySet parse(String yamlText) {
        Object root = new Yaml().load(yamlText);
        if (root == null) {
            return PolicySet.EMPTY;
        }
        Map<?, ?> document = map(root, "policies.yaml");
        rejectUnknownKeys(document, DOCUMENT_KEYS, "policies.yaml");
        boolean dryRun = dryRun(document.get("mode"));
        Object rules = document.get("rules");
        List<PolicyRule> parsed = rules == null ? List.of() : list(rules, "rules").stream().map(this::rule).toList();
        return new PolicySet(parsed, dryRun, regions(document.get("providerRegions")));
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
        PolicyMatch parsedMatch = PolicyMatch.builder()
                .keyTags(strings(match.get("keyTags")))
                .routeAliases(strings(match.get("routeAlias")))
                .routeAliasesNotIn(strings(match.get("routeAliasNotIn")))
                .temperatureAbove(number(match.get("temperatureAbove"), "temperatureAbove", id))
                .maxTokensAbove(integer(match.get("maxTokensAbove"), "maxTokensAbove", id))
                .topPAbove(number(match.get("topPAbove"), "topPAbove", id))
                .models(strings(match.get("model")))
                .providers(strings(match.get("provider")))
                .providersNotIn(strings(match.get("providerNotIn")))
                .regions(strings(match.get("region")))
                .regionsNotIn(strings(match.get("regionNotIn")))
                .build();
        return new PolicyRule(id, parsedMatch, effect(rule.get("action"), id),
                rule.get("reason") == null ? null : string(rule.get("reason"), "reason"),
                forced(rule.get("set"), id));
    }

    private static ForcedParameters forced(Object raw, String id) {
        if (raw == null) {
            return ForcedParameters.NONE;
        }
        Map<?, ?> set = map(raw, "set of rule '" + id + "'");
        rejectUnknownKeys(set, SET_KEYS, "set of rule '" + id + "'");
        return new ForcedParameters(number(set.get("temperature"), "temperature", id), integer(set.get("max_tokens"), "max_tokens", id),
                number(set.get("top_p"), "top_p", id));
    }

    private static Map<String, String> regions(Object raw) {
        if (raw == null) {
            return Map.of();
        }
        return map(raw, "providerRegions").entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(e -> String.valueOf(e.getKey()), e -> string(e.getValue(), "region of provider " + e.getKey())));
    }

    private static PolicyEffect effect(Object action, String id) {
        String name = string(action, "action of rule '" + id + "'");
        try {
            return PolicyEffect.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("rule '" + id + "' has unknown action '" + name + "' (expected allow, deny or force)", e);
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

    private static Double number(Object raw, String field, String id) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        throw new IllegalArgumentException(field + " of rule '" + id + "' must be a number, got '" + raw + "'");
    }

    private static Integer integer(Object raw, String field, String id) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Integer n) {
            return n;
        }
        throw new IllegalArgumentException(field + " of rule '" + id + "' must be a whole number, got '" + raw + "'");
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
