package com.aether.gateway.providers.masterkey;

import com.aether.gateway.core.port.MasterKeySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Issue #115: the master key read from a file - a Kubernetes or Docker
 * secret, or a file a Vault agent renders - so it never sits in the
 * process environment. Errors name the path, never the content.
 */
public final class FileMasterKeySource implements MasterKeySource {

    private final Path file;

    public FileMasterKeySource(Path file) {
        this.file = file;
    }

    @Override
    public Optional<String> currentKey() {
        String content;
        try {
            content = Files.readString(file).strip();
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the credential master key file " + file);
        }
        if (content.isEmpty()) {
            throw new IllegalStateException("The credential master key file " + file + " is empty");
        }
        return Optional.of(content);
    }
}
