package com.aether.gateway.core.domain.credentials;

import java.time.Instant;

/** Issue #115: the only view of a credential the admin API ever returns. */
public record ProviderCredentialSummary(String name, String keyId, Instant createdAt, Instant updatedAt) {

    static ProviderCredentialSummary of(StoredProviderCredential stored) {
        return new ProviderCredentialSummary(stored.name(), stored.secret().keyId(), stored.createdAt(), stored.updatedAt());
    }
}
