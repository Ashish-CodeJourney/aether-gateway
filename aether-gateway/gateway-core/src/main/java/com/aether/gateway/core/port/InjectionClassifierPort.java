package com.aether.gateway.core.port;

/**
 * Issue #31: an optional model-based judgement of whether one tool result tries to
 * instruct the model. Implementations may call any provider; the caller enforces the
 * latency budget, so a slow or failing call is handled by the configured fail mode.
 */
@FunctionalInterface
public interface InjectionClassifierPort {

    boolean isInjection(String text) throws Exception;

    /** The same classifier, calling its model through {@code chat} so the call is charged to that caller. */
    default InjectionClassifierPort chargedTo(ChatCompletionUseCase chat) {
        return this;
    }
}
