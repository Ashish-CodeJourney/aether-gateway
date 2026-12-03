package com.aether.gateway.quota;

import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.PiiPolicyAdminPort;
import com.aether.gateway.core.port.PiiPolicyLookupPort;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class PiiPolicyStoreContract {

    public record PiiPolicyStore(ApiKeyAdminPort keys, PiiPolicyLookupPort lookup, PiiPolicyAdminPort admin) {
    }

    protected abstract PiiPolicyStore store();

    private String newKeyId() {
        return store().keys().create("pii-contract", List.of(), null, null, null, null).summary().id();
    }

    @Test
    void aNewKeyHasPiiProtectionOff() {
        String keyId = newKeyId();

        assertThat(store().lookup().policyFor(keyId)).isEqualTo(PiiPolicy.OFF);
        assertThat(store().admin().find(keyId)).contains(PiiPolicy.OFF);
    }

    @Test
    void anUpdatedPolicyIsWhatTheLookupReturns() {
        String keyId = newKeyId();
        var policy = new PiiPolicy(PiiMode.REDACT, EnumSet.of(PiiCategory.EMAIL, PiiCategory.SECRET));

        assertThat(store().admin().update(keyId, policy)).isTrue();

        assertThat(store().lookup().policyFor(keyId)).isEqualTo(policy);
        assertThat(store().admin().find(keyId)).contains(policy);
    }

    @Test
    void aPolicyCanBeReplacedAndTurnedBackOff() {
        String keyId = newKeyId();
        store().admin().update(keyId, PiiPolicy.of(PiiMode.BLOCK));

        store().admin().update(keyId, PiiPolicy.OFF);

        assertThat(store().lookup().policyFor(keyId)).isEqualTo(PiiPolicy.OFF);
    }

    @Test
    void aPolicyWithNoCategoriesRoundTrips() {
        String keyId = newKeyId();
        var policy = new PiiPolicy(PiiMode.MASK, EnumSet.noneOf(PiiCategory.class));

        store().admin().update(keyId, policy);

        assertThat(store().lookup().policyFor(keyId)).isEqualTo(policy);
    }

    @Test
    void policiesAreIsolatedPerKey() {
        String first = newKeyId();
        String second = newKeyId();

        store().admin().update(first, PiiPolicy.of(PiiMode.BLOCK));

        assertThat(store().lookup().policyFor(second)).isEqualTo(PiiPolicy.OFF);
    }

    @Test
    void anUnknownKeyHasNoPolicyAndCannotBeUpdated() {
        String unknown = UUID.randomUUID().toString();

        assertThat(store().admin().find(unknown)).isEmpty();
        assertThat(store().admin().update(unknown, PiiPolicy.of(PiiMode.MASK))).isFalse();
        assertThat(store().lookup().policyFor(unknown)).isEqualTo(PiiPolicy.OFF);
    }
}
