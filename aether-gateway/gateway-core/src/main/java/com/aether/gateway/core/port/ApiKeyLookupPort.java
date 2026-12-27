package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ApiKeyContext;

import java.util.Optional;

/** Looks up the quota limits and tags of a presented API key; empty when the key is not recognised. */
public interface ApiKeyLookupPort {
    Optional<ApiKeyContext> findByRawKey(String rawKey);
}
