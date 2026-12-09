package com.aether.gateway.core.domain;

public enum SessionRejection {
    BUDGET_EXCEEDED("session_budget_exceeded"),
    TURN_LIMIT("session_turn_limit"),
    RUN_BUDGET_EXCEEDED("run_budget_exceeded"),
    RUN_STEP_LIMIT("run_step_limit"),
    TOOL_LOOP("tool_loop_detected"),
    STORE_UNAVAILABLE("session_store_unavailable");

    private final String errorCode;

    SessionRejection(String errorCode) {
        this.errorCode = errorCode;
    }

    public String errorCode() {
        return errorCode;
    }
}
