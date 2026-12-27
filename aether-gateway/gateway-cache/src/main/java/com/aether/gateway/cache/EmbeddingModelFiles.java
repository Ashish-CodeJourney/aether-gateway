package com.aether.gateway.cache;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The embedding model's two files, read into memory and checked against
 * the {@link EmbeddingModelManifest}: an instance only ever holds bytes
 * whose SHA-256 matched, so whatever is built from it is the pinned model.
 *
 * <p>The files come from one of two places. A {@link LocalDirectory} is
 * read as it is and the network is never touched; that is how the
 * official images work, and how an operator ships the files themselves.
 * A {@link Download} looks in its cache directory first and fetches what
 * is missing from the pinned source, or from a mirror.
 */
public final class EmbeddingModelFiles {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingModelFiles.class);

    /**
     * How recently a file shorter than expected must have changed to count
     * as a copy in progress, which is retried. Once it has been left alone
     * this long it is the wrong file, and is refused like any other.
     */
    private static final Duration STILL_ARRIVING = Duration.ofMinutes(1);

    /**
     * Where releases up to 1.6 kept their downloads, relative to the cache
     * directory: Spring AI's resource cache names each file's directory
     * after the URL it came from. Those files are the same model, so a
     * deployment that already has them keeps starting without a download.
     */
    private static final Map<String, String> EARLIER_SOURCE = Map.of(
            EmbeddingModelManifest.MODEL,
            "https://media.githubusercontent.com/media/spring-projects/spring-ai/refs/heads/main/models/spring-ai-transformers/src/main/resources/onnx/all-MiniLM-L6-v2/",
            EmbeddingModelManifest.TOKENIZER,
            "https://raw.githubusercontent.com/spring-projects/spring-ai/main/models/spring-ai-transformers/src/main/resources/onnx/all-MiniLM-L6-v2/");

    /** Where the files come from. */
    public sealed interface Source permits LocalDirectory, Download {
    }

    /** A directory that already holds {@code model.onnx} and {@code tokenizer.json}. Nothing is downloaded. */
    public record LocalDirectory(Path directory) implements Source {
    }

    /**
     * Files kept in {@code cacheDirectory}, downloaded when they are not
     * there yet: from {@code mirror} (as {@code <mirror>/<name>}) when one
     * is given, otherwise from each file's pinned source.
     */
    public record Download(Path cacheDirectory, Optional<URI> mirror, RetryingModelResource.RetryPolicy retry)
            implements Source {
    }

    private final byte[] model;
    private final byte[] tokenizer;

    private EmbeddingModelFiles(byte[] model, byte[] tokenizer) {
        this.model = model;
        this.tokenizer = tokenizer;
    }

    /**
     * Reads and verifies both files.
     *
     * @throws EmbeddingModelChecksumException a file is not the one the manifest pins; never worth retrying
     * @throws IOException a file is missing or its source could not be reached
     */
    public static EmbeddingModelFiles load(EmbeddingModelManifest manifest, Source source) throws IOException {
        byte[] tokenizer = read(manifest.tokenizer(), source);
        byte[] model = read(manifest.model(), source);
        return new EmbeddingModelFiles(model, tokenizer);
    }

    /** The ONNX model. */
    public byte[] model() {
        return model;
    }

    /** The tokenizer definition. */
    public byte[] tokenizer() {
        return tokenizer;
    }

    private static byte[] read(EmbeddingModelManifest.Entry file, Source source) throws IOException {
        return switch (source) {
            case LocalDirectory local -> readLocal(file, local.directory());
            case Download download -> readOrDownload(file, download);
        };
    }

    private static byte[] readLocal(EmbeddingModelManifest.Entry file, Path directory) throws IOException {
        Path path = directory.resolve(file.name());
        if (!Files.isRegularFile(path)) {
            throw new IOException("The embedding model file " + path + " does not exist."
                    + " aether.cache.embedding.model-dir (AETHER_CACHE_EMBEDDING_MODEL_DIR) must name a directory holding "
                    + EmbeddingModelManifest.MODEL + " and " + EmbeddingModelManifest.TOKENIZER);
        }
        long size = Files.size(path);
        if (size < file.size() && changedWithin(STILL_ARRIVING, path)) {
            throw new IOException("The embedding model file " + path + " is incomplete: " + size + " of " + file.size()
                    + " bytes. A file still being copied is picked up once it is whole");
        }
        byte[] bytes = Files.readAllBytes(path);
        String actual = sha256(bytes);
        if (!actual.equals(file.sha256())) {
            throw new EmbeddingModelChecksumException(refusal(file, path.toString(), actual));
        }
        return bytes;
    }

    private static boolean changedWithin(Duration window, Path path) throws IOException {
        return Files.getLastModifiedTime(path).toInstant().isAfter(Instant.now().minus(window));
    }

    private static byte[] readOrDownload(EmbeddingModelManifest.Entry file, Download download) throws IOException {
        Path kept = download.cacheDirectory().resolve(file.name());
        for (Path candidate : List.of(kept, earlierLocation(download.cacheDirectory(), file.name()))) {
            Optional<byte[]> verified = readIfItVerifies(file, candidate);
            if (verified.isPresent()) {
                return verified.get();
            }
        }
        URI from = download.mirror().map(mirror -> under(mirror, file.name())).orElse(file.source());
        byte[] bytes = fetch(file, from, download.retry());
        String actual = sha256(bytes);
        if (!actual.equals(file.sha256())) {
            throw new EmbeddingModelChecksumException(refusal(file, from.toString(), actual));
        }
        keep(kept, bytes);
        return bytes;
    }

    private static Optional<byte[]> readIfItVerifies(EmbeddingModelManifest.Entry file, Path candidate) {
        try {
            if (!Files.isRegularFile(candidate) || Files.size(candidate) != file.size()) {
                return Optional.empty();
            }
            byte[] bytes = Files.readAllBytes(candidate);
            return sha256(bytes).equals(file.sha256()) ? Optional.of(bytes) : Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static Path earlierLocation(Path cacheDirectory, String name) {
        String source = EARLIER_SOURCE.getOrDefault(name, "");
        return cacheDirectory
                .resolve(UUID.nameUUIDFromBytes(source.getBytes(StandardCharsets.UTF_8)).toString())
                .resolve(name);
    }

    private static URI under(URI mirror, String name) {
        String base = mirror.toString();
        return URI.create((base.endsWith("/") ? base : base + "/") + name);
    }

    private static byte[] fetch(EmbeddingModelManifest.Entry file, URI from, RetryingModelResource.RetryPolicy retry)
            throws IOException {
        try (InputStream body = new RetryingModelResource(from.toString(), retry, file.size()).getInputStream()) {
            return body.readAllBytes();
        } catch (RetryingModelResource.TooLargeException e) {
            throw new EmbeddingModelChecksumException("Refusing " + file.name() + " from " + from
                    + ": it is longer than the " + file.size() + " bytes this release pins. Nothing was loaded.");
        }
    }

    private static void keep(Path target, byte[] bytes) {
        Path partial = null;
        try {
            Files.createDirectories(target.getParent());
            partial = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".part");
            Files.write(partial, bytes);
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.warn("Could not keep {} ({}); it will be downloaded again at the next start", target, e.toString());
            deleteQuietly(partial);
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            if (file != null) {
                Files.deleteIfExists(file);
            }
        } catch (IOException ignored) {
            // A leftover partial file is never read: only the final name is.
        }
    }

    private static String refusal(EmbeddingModelManifest.Entry file, String origin, String actual) {
        return "Refusing " + file.name() + " from " + origin + ": its SHA-256 is " + actual + ", expected "
                + file.sha256() + ". It is not the file this release pins. Nothing was loaded.";
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime provides SHA-256", e);
        }
    }
}
