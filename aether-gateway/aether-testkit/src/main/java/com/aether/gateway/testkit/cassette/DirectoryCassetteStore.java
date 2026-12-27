package com.aether.gateway.testkit.cassette;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Cassettes as files under a directory. A directory inside a build's
 * {@code resources} folder is also on the test classpath, where it does
 * not depend on the JVM's working directory; a cassette that is not in
 * the directory is read from there.
 */
final class DirectoryCassetteStore implements CassetteStore {

    private static final String RESOURCES = "resources";

    private final Path root;
    private final Optional<String> classpathFolder;

    DirectoryCassetteStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
        this.classpathFolder = classpathFolderOf(this.root);
    }

    /** {@code src/test/resources/aether-cassettes} is {@code aether-cassettes} on the classpath; a path with no {@code resources} is not on it. */
    private static Optional<String> classpathFolderOf(Path root) {
        List<String> names = IntStream.range(0, root.getNameCount()).mapToObj(index -> root.getName(index).toString()).toList();
        int resources = names.lastIndexOf(RESOURCES);
        return resources < 0 ? Optional.empty() : Optional.of(String.join("/", names.subList(resources + 1, names.size())));
    }

    @Override
    public Optional<String> read(String name) {
        Path file = fileOf(name);
        try {
            return Optional.of(Files.readString(file, StandardCharsets.UTF_8));
        } catch (NoSuchFileException absent) {
            return resourceOf(name).flatMap(DirectoryCassetteStore::readResource);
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
        Path file = fileOf(name);
        return Files.exists(file)
                ? file.toString()
                : resourceOf(name).filter(resource -> readResource(resource).isPresent()).map(resource -> "classpath:" + resource).orElse(file.toString());
    }

    @Override
    public String searched(String name) {
        return fileOf(name) + resourceOf(name).map(resource -> " or on the classpath as " + resource).orElse("");
    }

    private Optional<String> resourceOf(String name) {
        return classpathFolder.map(folder -> (folder.isEmpty() ? "" : folder + "/") + CassetteNames.requireValid(name) + ".json");
    }

    private static Optional<String> readResource(String resource) {
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        ClassLoader loader = context == null ? DirectoryCassetteStore.class.getClassLoader() : context;
        try (InputStream in = loader.getResourceAsStream(resource)) {
            return in == null ? Optional.empty() : Optional.of(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException failed) {
            throw new UncheckedIOException("Could not read cassette " + resource + " from the classpath", failed);
        }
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
