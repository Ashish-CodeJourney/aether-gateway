package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;

/**
 * Thrown by a {@link MockLlm} that receives a request none of its rules
 * match. It is an {@link AssertionError} so it fails the test instead of
 * being handled as a provider failure, and its message lists the request
 * and every scripted rule.
 */
public final class UnmatchedRequestError extends AssertionError {

    private final String providerName;
    private final transient ChatCompletionRequest request;

    UnmatchedRequestError(String message, String providerName, ChatCompletionRequest request) {
        super(message);
        this.providerName = providerName;
        this.request = request;
    }

    public String providerName() {
        return providerName;
    }

    public ChatCompletionRequest request() {
        return request;
    }
}
