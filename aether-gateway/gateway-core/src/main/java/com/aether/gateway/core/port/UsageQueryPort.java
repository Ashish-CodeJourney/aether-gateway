package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.UsageAggregate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Usage totals from the request log, as served by {@code GET /admin/usage?from=&to=&groupBy=key|provider|model|route|customer|feature}. */
public interface UsageQueryPort {
    default List<UsageAggregate> query(Instant from, Instant to, String groupBy) {
        return query(from, to, groupBy, Optional.empty());
    }

    List<UsageAggregate> query(Instant from, Instant to, String groupBy, Optional<UUID> apiKeyId);
}
