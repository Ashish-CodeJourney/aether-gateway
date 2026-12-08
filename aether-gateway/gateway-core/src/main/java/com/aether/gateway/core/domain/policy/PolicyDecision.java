package com.aether.gateway.core.domain.policy;

public sealed interface PolicyDecision {

    record Allowed() implements PolicyDecision {
    }

    record Denied(String ruleId, String reason) implements PolicyDecision {
    }

    /** Dry-run mode: the rule that would have denied the request, which goes ahead anyway. */
    record WouldDeny(String ruleId, String reason) implements PolicyDecision {
    }
}
