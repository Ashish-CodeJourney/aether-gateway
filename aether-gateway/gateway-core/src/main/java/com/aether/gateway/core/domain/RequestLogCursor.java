package com.aether.gateway.core.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record RequestLogCursor(Instant createdAt, UUID id) {

    public RequestLogCursor {
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(id, "id");
    }
}
