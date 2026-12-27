package com.aether.gateway.core.domain.credentials;

import java.time.Instant;

/** What the database holds for one provider credential - never the plaintext. */
public record StoredProviderCredential(String name, EncryptedSecret secret, Instant createdAt, Instant updatedAt) {
}
