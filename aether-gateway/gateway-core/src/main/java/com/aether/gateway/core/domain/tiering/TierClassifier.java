package com.aether.gateway.core.domain.tiering;

import com.aether.gateway.core.domain.ChatCompletionRequest;

/** Issue #28: pluggable judgement of how capable a model a request needs. */
@FunctionalInterface
public interface TierClassifier {

    Tier classify(ChatCompletionRequest request);

    /** A classifier that needs to call a model gets its client here; the others ignore it. */
    default TierClassifier bind(TierModelClient client) {
        return this;
    }
}
