package com.aether.gateway.core.domain.policy;

public record PolicyRule(String id, PolicyMatch match, PolicyEffect effect, String reason) {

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
    }
}
