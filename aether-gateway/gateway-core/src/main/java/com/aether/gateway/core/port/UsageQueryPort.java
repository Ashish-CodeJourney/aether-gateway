package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.UsageAggregate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** F8.4: {@code GET /admin/usage?from=&to=&groupBy=key|provider|model|route}, built on Phase 08's request log. */
public interface UsageQueryPort {
    default List<UsageAggregate> query(Instant from, Instant to, String groupBy) {
        return query(from, to, groupBy, Optional.empty());
    }

    List<UsageAggregate> query(Instant from, Instant to, String groupBy, Optional<UUID> apiKeyId);
}
