package com.aether.gateway.core.domain;

/** The result of applying a key's {@link PayloadLimits} to a request. */
public sealed interface PayloadOutcome {

    /** The request (possibly with older bulky content replaced) fits; {@code trimmedBytes} is how much trimming removed. */
    record Within(ChatCompletionRequest request, long trimmedBytes) implements PayloadOutcome {
    }

    /** The request breaks a limit that trimming cannot fix; the caller answers 413 with {@code errorCode}. */
    record Exceeded(String errorCode, String message) implements PayloadOutcome {
    }
}
