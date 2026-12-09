package com.aether.gateway.core.domain.receipt;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;

/**
 * Issue #108: the per-request ledger behind a receipt's
 * {@code optimizations_applied}. One instance lives for exactly one request;
 * any step that changes what the request costs calls {@link #record(String)}
 * with a short snake_case name (built-ins: {@code cache}, {@code tier},
 * {@code payload_trim}, {@code pii_redaction}). Names are deduplicated and
 * listed in sorted order, so recording order never changes the signature.
 */
public final class OptimizationsApplied {

    private final Set<String> names = new ConcurrentSkipListSet<>();

    public void record(String name) {
        names.add(name);
    }

    public List<String> names() {
        return List.copyOf(names);
    }
}
