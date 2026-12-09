package com.aether.gateway.core.domain.credentials;

import com.aether.gateway.core.port.ProviderCredentialStorePort;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;

/**
 * Issue #115: the one place provider credentials are sealed and opened.
 * Plaintext enters through {@link #create}/{@link #rotate} and leaves only
 * through {@link #reveal}, which the provider wiring calls when it builds
 * an upstream call. With no master key configured the vault is disabled:
 * writes and reveals refuse, env-var credentials are unaffected.
 * Revealed secrets are cached in memory for {@code cacheTtl} so the store
 * is not read on every upstream call; a rotate, delete or re-encrypt
 * through this vault drops the entry at once, while a change made by
 * another gateway instance shows up here once the entry expires.
 */
public final class ProviderCredentialVault {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    private final ProviderCredentialStorePort store;
    private final Optional<CredentialCipher> cipher;
    private record Cached(String secret, Instant expiresAt) {
        @Override
        public String toString() {
            return "Cached[expiresAt=" + expiresAt + "]";
        }
    }

    private final InstantSource clock;
    private final Duration cacheTtl;
    private final ConcurrentMap<String, Cached> cache = new ConcurrentHashMap<>();

    public ProviderCredentialVault(ProviderCredentialStorePort store, Optional<CredentialCipher> cipher, InstantSource clock) {
        this(store, cipher, clock, Duration.ZERO);
    }

    public ProviderCredentialVault(ProviderCredentialStorePort store, Optional<CredentialCipher> cipher, InstantSource clock,
                                   Duration cacheTtl) {
        this.store = store;
        this.cipher = cipher;
        this.clock = clock;
        this.cacheTtl = cacheTtl;
    }

    public boolean enabled() {
        return cipher.isPresent();
    }

    public Optional<ProviderCredentialSummary> create(String name, String secret) {
        CredentialCipher c = requireCipher();
        validate(name, secret);
        Instant now = clock.instant();
        StoredProviderCredential stored = new StoredProviderCredential(name, c.encrypt(name, secret), now, now);
        return store.create(stored) ? Optional.of(ProviderCredentialSummary.of(stored)) : Optional.empty();
    }

    public Optional<ProviderCredentialSummary> rotate(String name, String secret) {
        CredentialCipher c = requireCipher();
        validate(name, secret);
        return store.find(name).flatMap(existing -> {
            StoredProviderCredential next = new StoredProviderCredential(
                    name, c.encrypt(name, secret), existing.createdAt(), clock.instant());
            cache.remove(name);
            boolean replaced = store.replace(next);
            cache.remove(name);
            return replaced ? Optional.of(ProviderCredentialSummary.of(next)) : Optional.empty();
        });
    }

    public Optional<String> reveal(String name) {
        CredentialCipher c = requireCipher();
        Instant now = clock.instant();
        Cached cached = cache.get(name);
        if (cached != null && now.isBefore(cached.expiresAt())) {
            return Optional.of(cached.secret());
        }
        Optional<String> secret = store.find(name).map(stored -> c.decrypt(name, stored.secret()));
        if (secret.isPresent() && cacheTtl.isPositive()) {
            cache.put(name, new Cached(secret.get(), now.plus(cacheTtl)));
        } else {
            cache.remove(name);
        }
        return secret;
    }

    public List<ProviderCredentialSummary> list() {
        return store.list().stream().map(ProviderCredentialSummary::of).toList();
    }

    public boolean delete(String name) {
        cache.remove(name);
        boolean deleted = store.delete(name);
        cache.remove(name);
        return deleted;
    }

    public int reEncryptAll() {
        CredentialCipher c = requireCipher();
        cache.clear();
        return (int) store.list().stream()
                .filter(stored -> !c.isCurrent(stored.secret()))
                .filter(stored -> store.replace(new StoredProviderCredential(stored.name(),
                        c.encrypt(stored.name(), c.decrypt(stored.name(), stored.secret())), stored.createdAt(), stored.updatedAt())))
                .count();
    }

    private CredentialCipher requireCipher() {
        return cipher.orElseThrow(CredentialStorageDisabledException::new);
    }

    private static void validate(String name, String secret) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("A credential name must be 1-128 characters of letters, digits, '.', '_' or '-'");
        }
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("A credential secret must not be blank");
        }
    }
}
