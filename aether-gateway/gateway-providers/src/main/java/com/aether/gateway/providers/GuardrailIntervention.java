package com.aether.gateway.providers;

import tools.jackson.databind.JsonNode;

import java.util.stream.Stream;

/**
 * What an Amazon Bedrock guardrail did when Bedrock says that one
 * intervened. Bedrock says so for an answer it replaced and also for one
 * in which it only masked some text, which is an ordinary answer. Only
 * the trace, when the guardrail is configured to send one, tells them
 * apart. The trace quotes the text that was masked, so nothing of it is
 * logged or passed on.
 */
public enum GuardrailIntervention {
    BLOCKED,
    MASKED,
    /** There is no trace to tell. */
    UNKNOWN;

    /** {@code trace} is the object with the {@code guardrail} trace in it, or null. */
    public static GuardrailIntervention in(JsonNode trace) {
        if (trace == null || Stream.of("guardrail", "guardrails").allMatch(name -> trace.path(name).isEmpty())) {
            return UNKNOWN;
        }
        return trace.findValues("action").stream().anyMatch(action -> "BLOCKED".equals(action.asString("")))
                ? BLOCKED
                : MASKED;
    }
}
