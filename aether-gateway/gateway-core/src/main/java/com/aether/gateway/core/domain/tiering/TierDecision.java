package com.aether.gateway.core.domain.tiering;

/** What the classifier chose, which tier actually served the request, and why. */
public record TierDecision(Tier classified, Tier effective, String targetAlias, Source source) {

    public enum Source {
        CLASSIFIER,
        SHADOW,
        OVERRIDE;

        public String label() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }
}
