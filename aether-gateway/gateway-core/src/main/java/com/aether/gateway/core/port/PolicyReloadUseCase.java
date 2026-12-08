package com.aether.gateway.core.port;

/** Driving port behind POST /admin/policies/reload: re-reads policies.yaml without a restart. */
public interface PolicyReloadUseCase {
    void reload();
}
