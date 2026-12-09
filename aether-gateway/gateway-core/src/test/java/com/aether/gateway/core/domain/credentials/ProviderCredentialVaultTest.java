package com.aether.gateway.core.domain.credentials;

import com.aether.gateway.core.port.ProviderCredentialStorePort;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.InstantSource;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static com.aether.gateway.core.domain.credentials.CredentialCipherTest.key;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProviderCredentialVaultTest {

    private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");

    private static final class MapStore implements ProviderCredentialStorePort {
        private final Map<String, StoredProviderCredential> rows = new ConcurrentHashMap<>();

        @Override
        public boolean create(StoredProviderCredential credential) {
            return rows.putIfAbsent(credential.name(), credential) == null;
        }

        @Override
        public boolean replace(StoredProviderCredential credential) {
            return rows.computeIfPresent(credential.name(), (name, old) -> credential) != null;
        }

        @Override
        public Optional<StoredProviderCredential> find(String name) {
            return Optional.ofNullable(rows.get(name));
        }

        @Override
        public List<StoredProviderCredential> list() {
            return rows.values().stream().sorted(Comparator.comparing(StoredProviderCredential::name)).toList();
        }

        @Override
        public boolean delete(String name) {
            return rows.remove(name) != null;
        }
    }

    private static ProviderCredentialVault vault(MapStore store, Instant now, MasterKey current, MasterKey... retired) {
        return new ProviderCredentialVault(store, Optional.of(new CredentialCipher(current, List.of(retired))), InstantSource.fixed(now));
    }

    private static ProviderCredentialVault vault(MapStore store, MasterKey current, MasterKey... retired) {
        return vault(store, NOW, current, retired);
    }

    @Test
    void aCreatedCredentialIsStoredEncryptedAndRevealedInMemory() {
        MapStore store = new MapStore();
        ProviderCredentialVault vault = vault(store, key("k1", 1));

        assertThat(vault.create("openai", "sk-live-secret")).contains(new ProviderCredentialSummary("openai", "k1", NOW, NOW));

        assertThat(store.find("openai").orElseThrow().toString()).doesNotContain("sk-live-secret");
        assertThat(vault.reveal("openai")).contains("sk-live-secret");
    }

    @Test
    void aNameCanOnlyBeCreatedOnce() {
        ProviderCredentialVault vault = vault(new MapStore(), key("k1", 1));
        vault.create("openai", "first");

        assertThat(vault.create("openai", "second")).isEmpty();
        assertThat(vault.reveal("openai")).contains("first");
    }

    @Test
    void rotatingReplacesTheSecretImmediately() {
        MapStore store = new MapStore();
        vault(store, key("k1", 1)).create("openai", "old");
        ProviderCredentialVault later = vault(store, NOW.plusSeconds(60), key("k1", 1));

        assertThat(later.rotate("openai", "new")).contains(new ProviderCredentialSummary("openai", "k1", NOW, NOW.plusSeconds(60)));
        assertThat(later.reveal("openai")).contains("new");
    }

    @Test
    void rotatingAnUnknownCredentialChangesNothing() {
        ProviderCredentialVault vault = vault(new MapStore(), key("k1", 1));

        assertThat(vault.rotate("nope", "x")).isEmpty();
        assertThat(vault.reveal("nope")).isEmpty();
    }

    @Test
    void blankOrMalformedNamesAndBlankSecretsAreRefused() {
        ProviderCredentialVault vault = vault(new MapStore(), key("k1", 1));

        assertThatThrownBy(() -> vault.create(" ", "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vault.create("open ai", "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vault.create("openai", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vault.create("openai", null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listingShowsSummariesOnly() {
        ProviderCredentialVault vault = vault(new MapStore(), key("k1", 1));
        vault.create("zeta", "z");
        vault.create("alpha", "a");

        assertThat(vault.list()).extracting(ProviderCredentialSummary::name).containsExactly("alpha", "zeta");
    }

    @Test
    void deletingForgetsTheSecret() {
        ProviderCredentialVault vault = vault(new MapStore(), key("k1", 1));
        vault.create("openai", "x");

        assertThat(vault.delete("openai")).isTrue();
        assertThat(vault.reveal("openai")).isEmpty();
        assertThat(vault.delete("openai")).isFalse();
    }

    @Test
    void reEncryptingMovesEveryStaleSecretToTheCurrentKey() {
        MapStore store = new MapStore();
        MasterKey old = key("k1", 1);
        vault(store, old).create("openai", "a");
        vault(store, old).create("groq", "b");
        ProviderCredentialVault rotated = vault(store, key("k2", 2), old);

        assertThat(rotated.reEncryptAll()).isEqualTo(2);

        assertThat(rotated.list()).extracting(ProviderCredentialSummary::keyId).containsOnly("k2");
        assertThat(vault(store, key("k2", 2)).reveal("openai")).contains("a");
        assertThat(rotated.reEncryptAll()).isZero();
    }

    @Test
    void withoutAMasterKeyWritesAreRefusedButListingStillWorks() {
        ProviderCredentialVault vault = new ProviderCredentialVault(new MapStore(), Optional.empty(), InstantSource.fixed(NOW));

        assertThat(vault.enabled()).isFalse();
        assertThatThrownBy(() -> vault.create("openai", "x")).isInstanceOf(CredentialStorageDisabledException.class);
        assertThatThrownBy(() -> vault.reveal("openai")).isInstanceOf(CredentialStorageDisabledException.class);
        assertThat(vault.list()).isEmpty();
    }

    private static final class CountingStore extends ForwardingStore {
        private final java.util.concurrent.atomic.AtomicInteger finds = new java.util.concurrent.atomic.AtomicInteger();

        CountingStore(MapStore delegate) {
            super(delegate);
        }

        @Override
        public Optional<StoredProviderCredential> find(String name) {
            finds.incrementAndGet();
            return super.find(name);
        }
    }

    private static class ForwardingStore implements ProviderCredentialStorePort {
        private final MapStore delegate;

        ForwardingStore(MapStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean create(StoredProviderCredential credential) {
            return delegate.create(credential);
        }

        @Override
        public boolean replace(StoredProviderCredential credential) {
            return delegate.replace(credential);
        }

        @Override
        public Optional<StoredProviderCredential> find(String name) {
            return delegate.find(name);
        }

        @Override
        public List<StoredProviderCredential> list() {
            return delegate.list();
        }

        @Override
        public boolean delete(String name) {
            return delegate.delete(name);
        }
    }

    private static ProviderCredentialVault cachingVault(ProviderCredentialStorePort store, java.util.concurrent.atomic.AtomicReference<Instant> now) {
        return new ProviderCredentialVault(store, Optional.of(new CredentialCipher(key("k1", 1), List.of())), now::get,
                java.time.Duration.ofSeconds(30));
    }

    @Test
    void revealedSecretsAreCachedForTheTtlSoTheStoreIsNotReadOnEveryCall() {
        CountingStore store = new CountingStore(new MapStore());
        var now = new java.util.concurrent.atomic.AtomicReference<>(NOW);
        ProviderCredentialVault vault = cachingVault(store, now);
        vault.create("openai", "sk-a");

        assertThat(vault.reveal("openai")).contains("sk-a");
        assertThat(vault.reveal("openai")).contains("sk-a");
        assertThat(store.finds).hasValue(1);

        now.set(NOW.plusSeconds(31));
        assertThat(vault.reveal("openai")).contains("sk-a");
        assertThat(store.finds).hasValue(2);
    }

    @Test
    void rotatingOrDeletingInvalidatesTheCachedSecretAtOnce() {
        CountingStore store = new CountingStore(new MapStore());
        var now = new java.util.concurrent.atomic.AtomicReference<>(NOW);
        ProviderCredentialVault vault = cachingVault(store, now);
        vault.create("openai", "sk-old");
        assertThat(vault.reveal("openai")).contains("sk-old");

        vault.rotate("openai", "sk-new");
        assertThat(vault.reveal("openai")).contains("sk-new");

        vault.delete("openai");
        assertThat(vault.reveal("openai")).isEmpty();
    }

    @Test
    void aMissingCredentialIsNotCachedSoCreatingItTakesEffectOnTheNextCall() {
        ProviderCredentialVault vault = cachingVault(new MapStore(), new java.util.concurrent.atomic.AtomicReference<>(NOW));

        assertThat(vault.reveal("openai")).isEmpty();
        vault.create("openai", "sk-a");
        assertThat(vault.reveal("openai")).contains("sk-a");
    }
}
