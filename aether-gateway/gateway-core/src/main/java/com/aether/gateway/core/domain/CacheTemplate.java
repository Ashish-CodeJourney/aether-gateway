package com.aether.gateway.core.domain;

import java.util.Map;

/**
 * Issue #112: marks a request whose cache key is (template identity, variable part) rather than its full
 * rendered text. {@link Registered} is a registry prompt ({@code X-Aether-Prompt}) at one exact version with
 * its variable values; {@link SystemPrompt} is a route with {@code cache.template: true}, where the system
 * messages are the template and the other turns are the variable part.
 */
public sealed interface CacheTemplate {

    CacheTemplate SYSTEM_PROMPT = new SystemPrompt();

    static CacheTemplate registered(String promptName, int version, Map<String, String> variables) {
        return new Registered(promptName, version, variables);
    }

    record Registered(String promptName, int version, Map<String, String> variables) implements CacheTemplate {
        public Registered {
            if (promptName == null || promptName.isBlank()) {
                throw new IllegalArgumentException("promptName must not be blank");
            }
            variables = variables == null ? Map.of() : Map.copyOf(variables);
        }
    }

    record SystemPrompt() implements CacheTemplate {
    }
}
