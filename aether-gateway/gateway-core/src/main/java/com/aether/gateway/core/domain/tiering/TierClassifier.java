package com.aether.gateway.core.domain.tiering;

import com.aether.gateway.core.domain.ChatCompletionRequest;

/** Issue #28: pluggable judgement of how capable a model a request needs. */
@FunctionalInterface
public interface TierClassifier {

    Tier classify(ChatCompletionRequest request);

    /** A classifier that needs to call a model gets its client here; the others ignore it. */
    /** True when classifying costs a model call, so the selector skips it when the client forced a tier. */
    default boolean callsModel() {
        return false;
    }

    default TierClassifier bind(TierModelClient client) {
        return this;
    }
}
