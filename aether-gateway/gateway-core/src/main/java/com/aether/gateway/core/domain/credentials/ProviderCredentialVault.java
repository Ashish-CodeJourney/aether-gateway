package com.aether.gateway.core.domain.credentials;

import com.aether.gateway.core.port.ProviderCredentialStorePort;

import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Issue #115: the one place provider credentials are sealed and opened.
 * Plaintext enters through {@link #create}/{@link #rotate} and leaves only
 * through {@link #reveal}, which the provider wiring calls when it builds
 * an upstream call. With no master key configured the vault is disabled:
 * writes and reveals refuse, env-var credentials are unaffected.
 */
public final class ProviderCredentialVault {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    private final ProviderCredentialStorePort store;
    private final Optional<CredentialCipher> cipher;
    private final InstantSource clock;

    public ProviderCredentialVault(ProviderCredentialStorePort store, Optional<CredentialCipher> cipher, InstantSource clock) {
        this.store = store;
        this.cipher = cipher;
        this.clock = clock;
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
            return store.replace(next) ? Optional.of(ProviderCredentialSummary.of(next)) : Optional.empty();
        });
    }

    public Optional<String> reveal(String name) {
        CredentialCipher c = requireCipher();
        return store.find(name).map(stored -> c.decrypt(name, stored.secret()));
    }

    public List<ProviderCredentialSummary> list() {
        return store.list().stream().map(ProviderCredentialSummary::of).toList();
    }

    public boolean delete(String name) {
        return store.delete(name);
    }

    public int reEncryptAll() {
        CredentialCipher c = requireCipher();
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
