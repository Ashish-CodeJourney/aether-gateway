package com.aether.gateway.testkit.cassette;

import java.nio.file.Path;
import java.util.Optional;

/**
 * Where cassettes are kept. A cassette is addressed by a name such as
 * {@code RefundAssistantTest/answersARefundQuestion}: a relative path
 * without an extension. Implement it to keep cassettes somewhere else;
 * {@link #write} must replace the cassette as a whole, so that a reader
 * never sees part of one.
 */
public interface CassetteStore {

    /** The cassette's content, or empty if there is no cassette of that name. */
    Optional<String> read(String name);

    /** Creates or replaces the cassette. */
    void write(String name, String content);

    /** Where this cassette is, or would be written if there is none yet, in words a failure message can show. */
    String locate(String name);

    /** Every place {@link #read} looks for this cassette, for the message of one that was not found. The same as {@link #locate} unless overridden. */
    default String searched(String name) {
        return locate(name);
    }

    /**
     * Cassettes as {@code <name>.json} files under a directory, usually
     * {@code src/test/resources/aether-cassettes}. A cassette is written
     * to a temporary file beside its target and then moved over it.
     *
     * <p>A relative directory is resolved against the JVM's working
     * directory, which an IDE may set to the project root and not the
     * module. Reading therefore does not depend on it: when the directory
     * is inside a {@code resources} folder, a cassette that is not found
     * in the directory is read from the classpath, where the build put
     * it ({@code src/test/resources/aether-cassettes/a/b.json} is the
     * resource {@code aether-cassettes/a/b.json}). Writing always goes to
     * the directory, and {@link #locate} gives the absolute path.
     */
    static CassetteStore directory(Path root) {
        return new DirectoryCassetteStore(root);
    }

    /** Cassettes held in memory, for tests of recording itself and for recordings that should not outlive the JVM. */
    static CassetteStore inMemory() {
        return new InMemoryCassetteStore();
    }
}
