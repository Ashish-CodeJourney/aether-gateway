package com.aether.gateway.core.domain.tiering;

import com.aether.gateway.core.domain.ChatCompletionRequest;

import java.util.Optional;

/**
 * Issue #28: combines a client override, the classifier and the rollout
 * mode into one decision. A classifier that fails is treated as having
 * chosen the strong tier, so a broken classifier never degrades quality.
 */
public final class TierSelector {

    private TierSelector() {
    }

    public static TierDecision decide(TierPolicy policy, ChatCompletionRequest request, Optional<Tier> override) {
        return decide(policy, request, override, TierModelClient.UNAVAILABLE);
    }

    public static TierDecision decide(
            TierPolicy policy, ChatCompletionRequest request, Optional<Tier> override, TierModelClient modelClient) {
        if (override.isPresent() && policy.classifier().callsModel()) {
            return decision(policy, override.get(), override.get(), TierDecision.Source.OVERRIDE);
        }
        Tier classified = classifySafely(policy.classifier().bind(modelClient), request);
        if (override.isPresent()) {
            return decision(policy, classified, override.get(), TierDecision.Source.OVERRIDE);
        }
        if (policy.mode() == TierMode.SHADOW) {
            return decision(policy, classified, Tier.STRONG, TierDecision.Source.SHADOW);
        }
        return decision(policy, classified, classified, TierDecision.Source.CLASSIFIER);
    }

    private static TierDecision decision(TierPolicy policy, Tier classified, Tier effective, TierDecision.Source source) {
        return new TierDecision(classified, effective, policy.aliasFor(effective), source);
    }

    private static Tier classifySafely(TierClassifier classifier, ChatCompletionRequest request) {
        try {
            return classifier.classify(request);
        } catch (RuntimeException e) {
            return Tier.STRONG;
        }
    }
}
