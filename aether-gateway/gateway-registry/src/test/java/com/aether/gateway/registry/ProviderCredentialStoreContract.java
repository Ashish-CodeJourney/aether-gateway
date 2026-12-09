package com.aether.gateway.registry;

import com.aether.gateway.core.domain.credentials.EncryptedSecret;
import com.aether.gateway.core.domain.credentials.StoredProviderCredential;
import com.aether.gateway.core.port.ProviderCredentialStorePort;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class ProviderCredentialStoreContract {

    private static final Instant CREATED = Instant.parse("2026-12-01T09:30:00Z");

    protected abstract ProviderCredentialStorePort store();

    protected static StoredProviderCredential credential(String name, String keyId, String ciphertext) {
        return new StoredProviderCredential(name, new EncryptedSecret(keyId, "bm9uY2Vub25jZTEy", ciphertext), CREATED, CREATED);
    }

    @Test
    void aCreatedCredentialCanBeFoundByName() {
        StoredProviderCredential openai = credential("openai", "k1", "Y2lwaGVy");

        assertThat(store().create(openai)).isTrue();

        assertThat(store().find("openai")).contains(openai);
    }

    @Test
    void aNameCanOnlyBeCreatedOnce() {
        store().create(credential("openai", "k1", "Zmlyc3Q="));

        assertThat(store().create(credential("openai", "k1", "c2Vjb25k"))).isFalse();
        assertThat(store().find("openai")).map(c -> c.secret().ciphertext()).contains("Zmlyc3Q=");
    }

    @Test
    void replacingSwapsTheSealedSecretAndTimestamps() {
        store().create(credential("openai", "k1", "b2xk"));
        StoredProviderCredential rotated = new StoredProviderCredential("openai",
                new EncryptedSecret("k2", "bmV3bm9uY2UxMjM0", "bmV3"), CREATED, CREATED.plusSeconds(60));

        assertThat(store().replace(rotated)).isTrue();

        assertThat(store().find("openai")).contains(rotated);
    }

    @Test
    void replacingAnUnknownCredentialDoesNothing() {
        assertThat(store().replace(credential("nope", "k1", "eA=="))).isFalse();
        assertThat(store().find("nope")).isEmpty();
    }

    @Test
    void listsEveryCredentialByName() {
        store().create(credential("zeta", "k1", "eg=="));
        store().create(credential("alpha", "k1", "YQ=="));

        assertThat(store().list()).extracting(StoredProviderCredential::name).containsExactly("alpha", "zeta");
    }

    @Test
    void aDeletedCredentialIsGone() {
        store().create(credential("openai", "k1", "eA=="));

        assertThat(store().delete("openai")).isTrue();

        assertThat(store().find("openai")).isEmpty();
        assertThat(store().delete("openai")).isFalse();
    }
}
