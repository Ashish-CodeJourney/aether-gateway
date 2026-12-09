package com.aether.gateway.core.domain;

/**
 * F4.9: the cache decision recorded on every request, mapping directly
 * to the {@code X-Aether-Cache} response header (PRD section 13.1):
 * {@code MISS} / {@code EXACT_HIT} / {@code SEMANTIC_HIT} / {@code BYPASS}, plus issue #111's
 * {@code SEMANTIC_VERIFIED_HIT} / {@code SEMANTIC_REJECTED} on routes whose near-matches a judge verifies.
 */
public sealed interface CacheDecision
        permits CacheDecision.ExactHit, CacheDecision.SemanticHit, CacheDecision.VerifiedSemanticHit, CacheDecision.SemanticRejected,
        CacheDecision.Miss, CacheDecision.Bypass {

    String headerValue();

    record ExactHit(String cacheEntryId, String responseBodyJson) implements CacheDecision {
        @Override
        public String headerValue() {
            return "EXACT_HIT";
        }
    }

    record SemanticHit(String cacheEntryId, String responseBodyJson, double similarity) implements CacheDecision {
        @Override
        public String headerValue() {
            return "SEMANTIC_HIT";
        }
    }

    /** Issue #111: a semantic near-match the route's judge confirmed, so it is served. */
    record VerifiedSemanticHit(String cacheEntryId, String responseBodyJson, double similarity) implements CacheDecision {
        @Override
        public String headerValue() {
            return "SEMANTIC_VERIFIED_HIT";
        }
    }

    /**
     * Issue #111: a semantic near-match the route's judge did not confirm (a "no", a timeout or an error);
     * it is not served and the request goes to the provider like a {@link Miss}.
     */
    record SemanticRejected(String cacheEntryId, double similarity) implements CacheDecision {
        @Override
        public String headerValue() {
            return "SEMANTIC_REJECTED";
        }
    }

    /** True for the decisions after which the provider's answer is stored: a plain miss and a rejected near-match. */
    static boolean storesResponse(CacheDecision decision) {
        return decision instanceof Miss || decision instanceof SemanticRejected;
    }

    record Miss() implements CacheDecision {
        @Override
        public String headerValue() {
            return "MISS";
        }
    }

    record Bypass(String reason) implements CacheDecision {
        @Override
        public String headerValue() {
            return "BYPASS";
        }
    }
}
