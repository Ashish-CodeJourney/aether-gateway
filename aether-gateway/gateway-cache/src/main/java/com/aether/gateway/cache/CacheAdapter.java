package com.aether.gateway.cache;

import com.aether.gateway.core.domain.CacheBypassRule;
import com.aether.gateway.core.domain.SemanticMatchingRule;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.CacheKey;
import com.aether.gateway.core.domain.CacheMatching;
import com.aether.gateway.core.domain.CacheThresholdGate;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EntityNumericGuard;
import com.aether.gateway.core.port.CachePort;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Orchestrates the exact-match and semantic lookup paths, applying the
 * bypass rule, threshold gate, and entity/numeric guard - all pure
 * gateway-core logic - against real Redis and pgvector state.
 *
 * <p>Any failure talking to Redis, Postgres, or the embedding
 * model is caught here and turned into {@code CacheDecision.Miss}
 * rather than propagated, so a cache outage degrades to "always call
 * the provider," never an error response. This is the deliberate
 * opposite of {@code RedisQuotaAdapter}'s fail-closed contract.
 *
 * <p>The embedding model may not be there (it is still being
 * fetched, or was turned off). A semantic route then caches exactly as
 * an exact-only route does, without waiting for the model: entries are
 * stored without an embedding and only an identical request hits.
 */
public class CacheAdapter implements CachePort {

    private static final int CANDIDATE_LIMIT = 5;

    private final RedisExactMatchStore redisStore;
    private final PgVectorCacheStore pgStore;
    private final ManagedEmbeddingModel embeddingModel;

    public CacheAdapter(
            RedisExactMatchStore redisStore,
            PgVectorCacheStore pgStore,
            EmbeddingGenerator embeddingGenerator) {
        this(redisStore, pgStore, ManagedEmbeddingModel.ready(embeddingGenerator));
    }

    public CacheAdapter(
            RedisExactMatchStore redisStore,
            PgVectorCacheStore pgStore,
            ManagedEmbeddingModel embeddingModel) {
        this.redisStore = redisStore;
        this.pgStore = pgStore;
        this.embeddingModel = embeddingModel;
    }

    @Override
    public CacheDecision lookup(
            String namespace, ChatCompletionRequest request, CacheMatching matching, boolean noCacheHeaderPresent) {
        Optional<String> bypass = CacheBypassRule.bypassReason(request, noCacheHeaderPresent);
        if (bypass.isPresent()) {
            return new CacheDecision.Bypass(bypass.get());
        }

        try {
            return lookupUnsafe(namespace, request, SemanticMatchingRule.effective(matching, request));
        } catch (RuntimeException e) {
            // ADR-005: fail open. A cache outage must never turn into a
            // user-visible error; falling through to Miss means the
            // request still gets served, just without a cache hit.
            return new CacheDecision.Miss();
        }
    }

    private CacheDecision lookupUnsafe(String namespace, ChatCompletionRequest request, CacheMatching matching) {
        String exactHash = CacheKey.exactHash(request);

        Optional<String> redisHit = redisStore.get(namespace, exactHash);
        if (redisHit.isPresent()) {
            return new CacheDecision.ExactHit(exactHash, redisHit.get());
        }

        Optional<CacheEntryRow> pgExact = pgStore.findByExactHash(namespace, exactHash);
        if (pgExact.isPresent()) {
            CacheEntryRow row = pgExact.get();
            Duration remainingTtl = Duration.between(Instant.now(), row.expiresAt());
            if (!remainingTtl.isNegative()) {
                redisStore.put(namespace, exactHash, row.responseBodyJson(), remainingTtl);
            }
            return new CacheDecision.ExactHit(row.id(), row.responseBodyJson());
        }

        return switch (matching) {
            case CacheMatching.ExactOnly exactOnly -> new CacheDecision.Miss();
            case CacheMatching.Semantic semantic -> embeddingModel.current()
                    .map(embedder -> semanticLookup(namespace, request, semantic.similarityThreshold(), embedder))
                    .orElseGet(CacheDecision.Miss::new);
        };
    }

    private CacheDecision semanticLookup(
            String namespace, ChatCompletionRequest request, double similarityThreshold, Embedder embedder) {
        String candidateText = canonicalPromptText(request);
        float[] embedding = embedder.embed(candidateText);
        Set<String> candidateFingerprint = fingerprint(request, candidateText);

        List<CacheEntryRow> candidates = pgStore.findNearest(namespace, embedding, CANDIDATE_LIMIT);
        for (CacheEntryRow candidate : candidates) {
            if (!CacheThresholdGate.isHit(candidate.similarity(), similarityThreshold)) {
                break; // sorted most-similar first; no later candidate can pass either
            }
            if (!candidateFingerprint.equals(parseFingerprint(candidate.entityFingerprint()))) {
                continue; // guard rejects this candidate specifically, not the whole lookup
            }
            return new CacheDecision.SemanticHit(candidate.id(), candidate.responseBodyJson(), candidate.similarity());
        }
        return new CacheDecision.Miss();
    }

    @Override
    public void store(String namespace, ChatCompletionRequest request, String responseBodyJson, Duration ttl, CacheMatching configured) {
        CacheMatching matching = SemanticMatchingRule.effective(configured, request);
        try {
            String exactHash = CacheKey.exactHash(request);
            String candidateText = canonicalPromptText(request);
            // Exact-only entries carry no embedding, which also keeps them
            // out of every semantic search (findNearest skips NULLs).
            float[] embedding = matching instanceof CacheMatching.Semantic
                    ? embeddingModel.current().map(embedder -> embedder.embed(candidateText)).orElse(null)
                    : null;
            String fingerprint = String.join(",", new TreeSet<>(fingerprint(request, candidateText)));
            Instant expiresAt = Instant.now().plus(ttl);

            pgStore.insert(namespace, exactHash, embedding, candidateText, responseBodyJson, request.model(), fingerprint, expiresAt);
            redisStore.put(namespace, exactHash, responseBodyJson, ttl);
        } catch (RuntimeException e) {
            // Fail open: failing to write to cache is not a correctness
            // problem, only a missed future cost optimisation.
        }
    }

    @Override
    public long invalidateByPrefix(String namespace, String keyPrefix) {
        try {
            // Exact-match lookups read Redis first, so a deleted row's Redis
            // copy must go too - otherwise it keeps being served until its TTL.
            List<String> deletedHashes = pgStore.deleteByNamespaceAndModelPrefix(namespace, keyPrefix);
            deletedHashes.forEach(exactHash -> redisStore.evict(namespace, exactHash));
            return deletedHashes.size();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    @Override
    public long countEntries(String namespace) {
        try {
            return pgStore.countByNamespace(namespace);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /**
     * Deliberately plain content only, no "role: " prefix: prefixing
     * broke {@link EntityNumericGuard}'s sentence-initial-stopword
     * detection, since the prompt's real first word was no longer at
     * the start of the string, causing phantom "entity:what"-style
     * tokens to appear whenever a message began with a common
     * interrogative like "What's ...". Joined with ". " rather than a
     * bare newline so each message still reads as starting a new
     * sentence for that same detection in multi-message conversations.
     */
    private String canonicalPromptText(ChatCompletionRequest request) {
        return CacheKey.semanticText(request);
    }

    /** A templated entry's fingerprint also names its template and version, and any entry's the penalties and the like it was asked with, so no semantic hit crosses them. */
    private static Set<String> fingerprint(ChatCompletionRequest request, String candidateText) {
        Set<String> fingerprint = new HashSet<>(EntityNumericGuard.fingerprint(candidateText));
        CacheKey.templateToken(request).ifPresent(fingerprint::add);
        fingerprint.addAll(CacheKey.slotTokens(request));
        CacheKey.parametersToken(request).ifPresent(fingerprint::add);
        return fingerprint;
    }

    private Set<String> parseFingerprint(String stored) {
        if (stored == null || stored.isBlank()) {
            return Set.of();
        }
        return new HashSet<>(Arrays.asList(stored.split(",")));
    }
}
