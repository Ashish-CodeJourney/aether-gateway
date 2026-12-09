package com.aether.gateway.core.domain.policy;

public record PolicyRule(String id, PolicyMatch match, PolicyEffect effect, String reason, ForcedParameters forced) {

    public PolicyRule {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("every policy rule needs an id");
        }
        if (match == null || effect == null) {
            throw new IllegalArgumentException("policy rule '" + id + "' needs a match and an action");
        }
        if (effect == PolicyEffect.DENY && (reason == null || reason.isBlank())) {
            throw new IllegalArgumentException("deny rule '" + id + "' needs a reason");
        }
        forced = forced == null ? ForcedParameters.NONE : forced;
        if (effect == PolicyEffect.FORCE && forced.isEmpty()) {
            throw new IllegalArgumentException("force rule '" + id + "' needs at least one parameter to set");
        }
        if (effect != PolicyEffect.FORCE && !forced.isEmpty()) {
            throw new IllegalArgumentException("rule '" + id + "' sets parameters but its action is not force");
        }
    }

    public PolicyRule(String id, PolicyMatch match, PolicyEffect effect, String reason) {
        this(id, match, effect, reason, ForcedParameters.NONE);
    }
}
