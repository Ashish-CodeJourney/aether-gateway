package com.aether.gateway.core.domain.tiering;

/** A tiered route's two tier route aliases, its rollout mode and its classifier. */
public record TierPolicy(String cheapAlias, String strongAlias, TierMode mode, TierClassifier classifier) {

    public String aliasFor(Tier tier) {
        return tier == Tier.CHEAP ? cheapAlias : strongAlias;
    }
}
