package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.RequestLogEntry;

/**
 * Writes the structured request log. Implementations must never block
 * the caller on the actual persistence, because a synchronous write
 * would silently add latency to every request, so {@code log} is
 * fire-and-forget from the caller's perspective; how the implementation
 * achieves that (a queue plus a background writer, a reactive sink, etc.)
 * is an adapter concern.
 */
public interface RequestLogPort {
    void log(RequestLogEntry entry);
}
