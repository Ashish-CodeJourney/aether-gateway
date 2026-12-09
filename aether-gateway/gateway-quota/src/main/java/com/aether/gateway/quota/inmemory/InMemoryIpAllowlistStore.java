package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.domain.IpAllowlist;
import com.aether.gateway.core.port.IpAllowlistStorePort;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryIpAllowlistStore implements IpAllowlistStorePort {

    private final Map<String, IpAllowlist> allowlistByKey = new ConcurrentHashMap<>();

    @Override
    public IpAllowlist find(String keyId) {
        return allowlistByKey.getOrDefault(keyId, IpAllowlist.NONE);
    }

    @Override
    public void save(String keyId, IpAllowlist allowlist) {
        allowlistByKey.put(keyId, allowlist);
    }
}
