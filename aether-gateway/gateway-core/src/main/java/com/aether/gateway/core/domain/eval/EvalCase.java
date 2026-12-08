package com.aether.gateway.core.domain.eval;

import java.util.Map;

/** Issue #30: one golden case: the variables to render the prompt with, and what the output must satisfy. */
public record EvalCase(String name, Map<String, String> variables, Expectation expectation) {

    public EvalCase {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("an evaluation case needs a name");
        }
        if (expectation == null) {
            throw new IllegalArgumentException("evaluation case '" + name + "' needs an expectation");
        }
        variables = variables == null ? Map.of() : Map.copyOf(variables);
    }
}
