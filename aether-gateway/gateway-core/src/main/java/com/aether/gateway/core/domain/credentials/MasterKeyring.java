package com.aether.gateway.core.domain.credentials;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Issue #115: turns the master-key settings into a {@link CredentialCipher}.
 * {@code retired} is a comma-separated list of {@code id:base64} entries
 * kept only so rows sealed under them can be read and re-encrypted.
 * Error messages name entries by position, never by content.
 */
public final class MasterKeyring {

    private MasterKeyring() {
    }

    public static Optional<CredentialCipher> fromSource(com.aether.gateway.core.port.MasterKeySource source, String currentId, String retired) {
        return cipher(source.currentKey().orElse(null), currentId, retired);
    }

    public static Optional<CredentialCipher> cipher(String currentBase64, String currentId, String retired) {
        if (currentBase64 == null || currentBase64.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new CredentialCipher(MasterKey.fromBase64(currentId, currentBase64), retiredKeys(retired)));
    }

    private static List<MasterKey> retiredKeys(String retired) {
        if (retired == null || retired.isBlank()) {
            return List.of();
        }
        String[] entries = retired.split(",");
        return Arrays.stream(entries).map(String::strip).map(entry -> {
            int colon = entry.indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("Each retired master key must be written as id:base64");
            }
            return MasterKey.fromBase64(entry.substring(0, colon), entry.substring(colon + 1));
        }).toList();
    }
}
