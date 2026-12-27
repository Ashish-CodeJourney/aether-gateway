package com.aether.gateway.cache;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The files that make up the embedding model, each pinned to a SHA-256
 * checksum, a size and the immutable revision it is published at. One
 * manifest ships with a release ({@code embedding-model.lock}, read by
 * {@link #pinned()}); the image build and {@code fetch-embedding-model.sh}
 * read the same file.
 */
public record EmbeddingModelManifest(List<Entry> files) {

    public static final String MODEL = "model.onnx";
    public static final String TOKENIZER = "tokenizer.json";

    private static final String RESOURCE = "embedding-model.lock";
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    /** One file: the name it is stored under, its checksum and size, and where it is published. */
    public record Entry(String name, String sha256, long size, URI source) {
    }

    public EmbeddingModelManifest {
        files = List.copyOf(files);
        for (String required : List.of(MODEL, TOKENIZER)) {
            if (files.stream().noneMatch(file -> file.name().equals(required))) {
                throw new IllegalArgumentException("The embedding model manifest does not name " + required);
            }
        }
    }

    /** The model this release was built and tested with. */
    public static EmbeddingModelManifest pinned() {
        try (InputStream lock = EmbeddingModelManifest.class.getResourceAsStream(RESOURCE)) {
            if (lock == null) {
                throw new IllegalStateException(RESOURCE + " is missing from the gateway-cache jar");
            }
            return parse(new String(lock.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static EmbeddingModelManifest parse(String text) {
        return new EmbeddingModelManifest(text.lines()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .map(EmbeddingModelManifest::parseLine)
                .toList());
    }

    private static Entry parseLine(String line) {
        String[] fields = line.split("\\s+");
        if (fields.length != 4 || !SHA_256.matcher(fields[0]).matches() || !fields[1].matches("\\d+")) {
            throw new IllegalArgumentException(
                    "Not a line of the embedding model manifest (sha256, bytes, name, source): " + line);
        }
        return new Entry(fields[2], fields[0], Long.parseLong(fields[1]), URI.create(fields[3]));
    }

    public Entry model() {
        return file(MODEL);
    }

    public Entry tokenizer() {
        return file(TOKENIZER);
    }

    private Entry file(String name) {
        return files.stream().filter(file -> file.name().equals(name)).findFirst().orElseThrow();
    }
}
