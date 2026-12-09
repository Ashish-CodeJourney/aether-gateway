package com.aether.gateway.core.domain.credentials;

import java.time.Instant;

/** Issue #115: what the database holds for one provider credential - never the plaintext. */
public record StoredProviderCredential(String name, EncryptedSecret secret, Instant createdAt, Instant updatedAt) {
}
