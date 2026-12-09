package com.aether.gateway.core.domain.optimise;

import com.aether.gateway.core.domain.ChatCompletionRequest;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/** Issue #113: the request to forward and the optimisation steps that changed it, in the order they ran. */
public record OptimisedRequest(ChatCompletionRequest request, List<AppliedOptimisation> applied) {

    public OptimisedRequest {
        applied = List.copyOf(applied);
    }

    /** One applied step and its estimated prompt tokens saved (zero for {@code output_cap}, which bounds output instead). */
    public record AppliedOptimisation(String step, long tokensSaved) {
    }

    /** The {@code X-Aether-Optimisations} value, absent when nothing was applied. */
    public Optional<String> headerValue() {
        return applied.isEmpty()
                ? Optional.empty()
                : Optional.of(applied.stream().map(AppliedOptimisation::step).collect(Collectors.joining(",")));
    }
}
