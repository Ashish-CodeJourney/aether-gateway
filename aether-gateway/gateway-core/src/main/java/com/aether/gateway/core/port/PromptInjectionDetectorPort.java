package com.aether.gateway.core.port;

import java.util.List;

/**
 * Inspects one tool result and names every injection signal it finds,
 * one entry per occurrence (e.g. {@code ["ignore_instructions", "hidden_unicode"]}).
 * An empty list means the text looks clean. Implementations must never retain or
 * log the text itself. The heuristic detector is the default; another
 * implementation, such as one backed by a model, can replace it.
 */
@FunctionalInterface
public interface PromptInjectionDetectorPort {

    List<String> detect(String text);

    /** The same detector with any model call it makes charged to a caller, through that caller's chat path. */
    default PromptInjectionDetectorPort chargedTo(ChatCompletionUseCase chat) {
        return this;
    }
}
