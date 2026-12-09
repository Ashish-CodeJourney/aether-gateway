package com.aether.gateway.core.domain.batch;

import com.aether.gateway.core.domain.ChatCompletionResponse;

/**
 * Issue #26: the result of one batch line from a provider whose batch
 * output is not OpenAI's: either a {@code response}, or an error with an
 * HTTP-like {@code status}, a {@code code} and a {@code message}.
 */
public record BatchOutcome(String customId, ChatCompletionResponse response, int status, String code, String message) {

    public static BatchOutcome succeeded(String customId, ChatCompletionResponse response) {
        return new BatchOutcome(customId, response, 200, null, null);
    }

    public static BatchOutcome failed(String customId, int status, String code, String message) {
        return new BatchOutcome(customId, null, status, code, message);
    }

    public boolean succeeded() {
        return response != null;
    }
}
