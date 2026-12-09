package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.IpAllowlist;

/** Issue #116: the addresses each key may be used from; {@link IpAllowlist#NONE} when nothing is stored. */
public interface IpAllowlistStorePort {

    IpAllowlistStorePort EMPTY = new IpAllowlistStorePort() {
        @Override
        public IpAllowlist find(String keyId) {
            return IpAllowlist.NONE;
        }

        @Override
        public void save(String keyId, IpAllowlist allowlist) {
            throw new UnsupportedOperationException("no IP allowlist store is configured");
        }
    };

    IpAllowlist find(String keyId);

    void save(String keyId, IpAllowlist allowlist);
}
