package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;

/**
 * Decides whether a {@link MockLlm} rule applies to a request. A lambda
 * works; {@link RequestMatchers#request()} builds the common cases and
 * describes itself in failure messages.
 */
@FunctionalInterface
public interface RequestMatcher {

    boolean matches(ChatCompletionRequest request);

    /** The condition in words, completing the sentence "when ...". Shown when no rule matches a request. */
    default String describe() {
        return "a custom predicate holds";
    }
}
