package com.aether.gateway.core.port;

import java.util.Optional;

/**
 * Issue #115: where the current credential master key comes from - an
 * environment variable, a mounted secret file, or a KMS that unwraps it.
 * Returns the Base64 of the 32-byte key, or empty when none is configured.
 * Implementations never log or echo the key.
 */
@FunctionalInterface
public interface MasterKeySource {

    Optional<String> currentKey();
}
