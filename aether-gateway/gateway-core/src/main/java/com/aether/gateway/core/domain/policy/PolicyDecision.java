package com.aether.gateway.core.domain.policy;

import java.util.List;

public sealed interface PolicyDecision {

    /** {@code forced} holds parameters force rules override, {@code forcedBy} the IDs of those rules in order. */
    record Allowed(ForcedParameters forced, List<String> forcedBy) implements PolicyDecision {

        public Allowed {
            forced = forced == null ? ForcedParameters.NONE : forced;
            forcedBy = forcedBy == null ? List.of() : List.copyOf(forcedBy);
        }

        public Allowed() {
            this(ForcedParameters.NONE, List.of());
        }
    }

    record Denied(String ruleId, String reason) implements PolicyDecision {
    }

    /** Dry-run mode: the rule that would have denied the request, which goes ahead anyway. */
    record WouldDeny(String ruleId, String reason) implements PolicyDecision {
    }
}
