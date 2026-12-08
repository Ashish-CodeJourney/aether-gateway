package com.aether.gateway.core.domain.tiering;

/** Issue #28: a tiered route's two tier route aliases, its rollout mode and its classifier. */
public record TierPolicy(String cheapAlias, String strongAlias, TierMode mode, TierClassifier classifier) {

    public String aliasFor(Tier tier) {
        return tier == Tier.CHEAP ? cheapAlias : strongAlias;
    }
}
