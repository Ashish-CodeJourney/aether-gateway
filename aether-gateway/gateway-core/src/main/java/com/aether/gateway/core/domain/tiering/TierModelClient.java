package com.aether.gateway.core.domain.tiering;

import com.aether.gateway.core.domain.ChatCompletionRequest;

/** Asks a (small) model a classification question and returns its text answer. */
@FunctionalInterface
public interface TierModelClient {

    TierModelClient UNAVAILABLE = request -> {
        throw new IllegalStateException("no model client is available to the tier classifier");
    };

    String answer(ChatCompletionRequest request);
}
