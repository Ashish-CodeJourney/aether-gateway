package com.aether.gateway.core.domain.audit;

import java.util.Set;
import java.util.UUID;

public record BodyCapture(Set<String> apiKeyIds) {

    public static final BodyCapture NONE = new BodyCapture(Set.of());

    public BodyCapture {
        apiKeyIds = Set.copyOf(apiKeyIds);
    }

    public boolean appliesTo(UUID apiKeyId) {
        return apiKeyId != null && apiKeyIds.contains(apiKeyId.toString());
    }
}
