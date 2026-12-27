package com.aether.gateway.testkit.cassette;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

final class DirectoryCassetteStore implements CassetteStore {

    private final Path root;

    DirectoryCassetteStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public Optional<String> read(String name) {
        Path file = fileOf(name);
        try {
            return Optional.of(Files.readString(file, StandardCharsets.UTF_8));
        } catch (NoSuchFileException absent) {
            return Optional.empty();
        } catch (IOException failed) {
            throw new UncheckedIOException("Could not read cassette " + file, failed);
        }
    }

    @Override
    public void write(String name, String content) {
        Path target = fileOf(name);
        Path temporary = null;
        try {
            Files.createDirectories(target.getParent());
            temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            moveOver(temporary, target);
        } catch (IOException failed) {
            deleteQuietly(temporary);
            throw new UncheckedIOException("Could not write cassette " + target, failed);
        }
    }

    @Override
    public String locate(String name) {
        return fileOf(name).toString();
    }

    private Path fileOf(String name) {
        return root.resolve(CassetteNames.requireValid(name) + ".json");
    }

    private static void moveOver(Path temporary, Path target) throws IOException {
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path temporary) {
        if (temporary == null) {
            return;
        }
        try {
            Files.deleteIfExists(temporary);
        } catch (IOException ignored) {
            // the write already failed; its error is the one to report
        }
    }
}
