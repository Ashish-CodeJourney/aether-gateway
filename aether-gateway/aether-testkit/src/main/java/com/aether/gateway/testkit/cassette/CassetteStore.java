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

    /** Where this cassette is, in words a failure message can show. */
    String locate(String name);

    /**
     * Cassettes as {@code <name>.json} files under a directory, usually
     * {@code src/test/resources/aether-cassettes}. A cassette is written
     * to a temporary file beside its target and then moved over it.
     */
    static CassetteStore directory(Path root) {
        return new DirectoryCassetteStore(root);
    }

    /** Cassettes held in memory, for tests of recording itself and for recordings that should not outlive the JVM. */
    static CassetteStore inMemory() {
        return new InMemoryCassetteStore();
    }
}
