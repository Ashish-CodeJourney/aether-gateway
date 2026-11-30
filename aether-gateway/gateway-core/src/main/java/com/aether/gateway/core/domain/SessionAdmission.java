package com.aether.gateway.core.domain;

public sealed interface SessionAdmission permits SessionAdmission.Admitted, SessionAdmission.Rejected {

    record Admitted(SessionTotals totals) implements SessionAdmission {
    }

    record Rejected(SessionRejection reason, SessionTotals totals) implements SessionAdmission {
    }
}
