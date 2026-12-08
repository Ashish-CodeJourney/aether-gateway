package com.aether.gateway.core.domain.batch;

import java.time.Instant;

/**
 * Issue #26: a batch input or output file as the gateway knows it. The
 * gateway hands out its own {@code id}; {@code providerFileId} is the
 * provider's id for the same file, never shown to the client.
 */
public record BatchFile(
        String id,
        String apiKeyId,
        String provider,
        String providerFileId,
        BatchFilePurpose purpose,
        String routeAlias,
        String model,
        Instant createdAt) {
}
