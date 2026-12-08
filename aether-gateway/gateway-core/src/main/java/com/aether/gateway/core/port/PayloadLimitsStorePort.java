package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.PayloadLimits;

import java.util.Optional;

/** Issue #35: payload limits an operator set for one key through the admin API; empty means "use the configured default". */
public interface PayloadLimitsStorePort {

    PayloadLimitsStorePort EMPTY = new PayloadLimitsStorePort() {
        @Override
        public Optional<PayloadLimits> find(String keyId) {
            return Optional.empty();
        }

        @Override
        public void save(String keyId, PayloadLimits limits) {
            throw new UnsupportedOperationException("no payload limits store is configured");
        }
    };

    Optional<PayloadLimits> find(String keyId);

    void save(String keyId, PayloadLimits limits);
}
