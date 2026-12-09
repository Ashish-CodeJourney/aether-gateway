package com.aether.gateway.quota;

import com.aether.gateway.core.domain.IpAllowlist;
import com.aether.gateway.core.port.IpAllowlistStorePort;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class IpAllowlistStoreContract {

    protected abstract IpAllowlistStorePort store();

    protected abstract String existingKeyId();

    @Test
    void aKeyWithNoStoredAllowlistAllowsEveryAddress() {
        assertThat(store().find(existingKeyId())).isEqualTo(IpAllowlist.NONE);
    }

    @Test
    void aStoredAllowlistIsReturnedInOrderForThatKey() {
        String keyId = existingKeyId();
        IpAllowlist allowlist = IpAllowlist.of(List.of("10.0.0.0/8", "2001:db8::/32", "203.0.113.9"));

        store().save(keyId, allowlist);

        assertThat(store().find(keyId)).isEqualTo(allowlist);
    }

    @Test
    void savingAgainReplacesTheWholeList() {
        String keyId = existingKeyId();
        store().save(keyId, IpAllowlist.of(List.of("10.0.0.0/8", "192.168.0.0/16")));

        store().save(keyId, IpAllowlist.of(List.of("203.0.113.9")));

        assertThat(store().find(keyId)).isEqualTo(IpAllowlist.of(List.of("203.0.113.9")));
    }

    @Test
    void savingAnEmptyListRemovesTheRestriction() {
        String keyId = existingKeyId();
        store().save(keyId, IpAllowlist.of(List.of("10.0.0.0/8")));

        store().save(keyId, IpAllowlist.NONE);

        assertThat(store().find(keyId)).isEqualTo(IpAllowlist.NONE);
    }

    @Test
    void anAllowlistIsScopedToItsKey() {
        store().save(existingKeyId(), IpAllowlist.of(List.of("10.0.0.0/8")));

        assertThat(store().find(existingKeyId())).isEqualTo(IpAllowlist.NONE);
    }
}
