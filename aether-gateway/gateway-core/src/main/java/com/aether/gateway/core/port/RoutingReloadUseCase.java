package com.aether.gateway.core.port;

/** Reloads the routing configuration, as triggered by POST /admin/routes/reload. */
public interface RoutingReloadUseCase {
    void reload();
}
