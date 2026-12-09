package com.aether.gateway.core.domain.credentials;

import com.aether.gateway.core.port.ProviderKeyMappingStorePort;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;

/**
 * Issue #115: which stored provider credential an API key brings for a
 * provider. Looked up on every upstream call, so lookups are cached per
 * key for {@code cacheTtl}; {@link #replace} drops the cached entry at once.
 */
public final class ProviderKeyMappings {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    private record Cached(Map<String, String> mapping, Instant expiresAt) {
    }

    private final ProviderKeyMappingStorePort store;
    private final InstantSource clock;
    private final Duration cacheTtl;
    private final ConcurrentMap<String, Cached> cache = new ConcurrentHashMap<>();

    public ProviderKeyMappings(ProviderKeyMappingStorePort store, InstantSource clock, Duration cacheTtl) {
        this.store = store;
        this.clock = clock;
        this.cacheTtl = cacheTtl;
    }

    public Optional<String> credentialFor(String apiKeyId, String providerName) {
        if (apiKeyId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(find(apiKeyId).get(providerName));
    }

    public Map<String, String> find(String apiKeyId) {
        Instant now = clock.instant();
        Cached cached = cache.get(apiKeyId);
        if (cached != null && now.isBefore(cached.expiresAt())) {
            return cached.mapping();
        }
        Map<String, String> mapping = Map.copyOf(store.find(apiKeyId));
        if (cacheTtl.isPositive()) {
            cache.put(apiKeyId, new Cached(mapping, now.plus(cacheTtl)));
        }
        return mapping;
    }

    public void replace(String apiKeyId, Map<String, String> mapping) {
        mapping.forEach((provider, credential) -> {
            if (provider == null || !NAME.matcher(provider).matches()
                    || credential == null || !NAME.matcher(credential).matches()) {
                throw new IllegalArgumentException(
                        "Provider and credential names must be 1-128 characters of letters, digits, '.', '_' or '-'");
            }
        });
        cache.remove(apiKeyId);
        store.save(apiKeyId, Map.copyOf(mapping));
        cache.remove(apiKeyId);
    }
}
