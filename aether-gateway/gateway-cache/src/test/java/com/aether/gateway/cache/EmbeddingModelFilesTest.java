package com.aether.gateway.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EmbeddingModelFilesTest {

    private static final byte[] MODEL = "the-model".getBytes(StandardCharsets.UTF_8);
    private static final byte[] TOKENIZER = "the-tokenizer".getBytes(StandardCharsets.UTF_8);
    private static final byte[] TAMPERED = "the-m0del".getBytes(StandardCharsets.UTF_8);
    private static final RetryingModelResource.RetryPolicy FAST = new RetryingModelResource.RetryPolicy(
            3, Duration.ofMillis(1), Duration.ofSeconds(2), Duration.ofSeconds(2));
    /** TEST-NET-1 (RFC 5737): never routed, so any attempt to reach it hangs until the connect timeout. */
    private static final URI UNROUTABLE = URI.create("http://192.0.2.1:81/models");

    private final Map<String, byte[]> served = new ConcurrentHashMap<>();
    private final Map<String, List<Integer>> statuses = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                requests.add(path);
                List<Integer> scripted = statuses.getOrDefault(path, List.of());
                long seen = requests.stream().filter(path::equals).count();
                int status = seen <= scripted.size() ? scripted.get((int) seen - 1) : 200;
                byte[] body = served.get(path);
                if (status != 200 || body == null) {
                    exchange.sendResponseHeaders(body == null && status == 200 ? 404 : status, -1);
                    return;
                }
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        served.put("/upstream/model.onnx", MODEL);
        served.put("/upstream/tokenizer.json", TOKENIZER);
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private String base() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    private EmbeddingModelManifest manifest() {
        return new EmbeddingModelManifest(List.of(
                new EmbeddingModelManifest.Entry("model.onnx", sha256(MODEL), MODEL.length, URI.create(base() + "/upstream/model.onnx")),
                new EmbeddingModelManifest.Entry(
                        "tokenizer.json", sha256(TOKENIZER), TOKENIZER.length, URI.create(base() + "/upstream/tokenizer.json"))));
    }

    private static EmbeddingModelFiles.Download download(Path cacheDirectory) {
        return new EmbeddingModelFiles.Download(cacheDirectory, Optional.empty(), FAST);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void downloadsBothFilesFromTheirPinnedSourcesAndVerifiesThem(@TempDir Path cacheDirectory) throws IOException {
        EmbeddingModelFiles files = EmbeddingModelFiles.load(manifest(), download(cacheDirectory));

        assertThat(files.model()).isEqualTo(MODEL);
        assertThat(files.tokenizer()).isEqualTo(TOKENIZER);
        assertThat(requests).containsExactlyInAnyOrder("/upstream/model.onnx", "/upstream/tokenizer.json");
    }

    @Test
    void aVerifiedDownloadIsKeptSoTheNextStartNeedsNoNetwork(@TempDir Path cacheDirectory) throws IOException {
        EmbeddingModelFiles.load(manifest(), download(cacheDirectory));
        EmbeddingModelManifest manifest = manifest();
        server.stop(0);

        EmbeddingModelFiles files = EmbeddingModelFiles.load(manifest, download(cacheDirectory));

        assertThat(files.model()).isEqualTo(MODEL);
        assertThat(files.tokenizer()).isEqualTo(TOKENIZER);
        assertThat(requests).hasSize(2);
    }

    @Test
    void aDownloadWithTheWrongChecksumIsRefusedAndNotRetried(@TempDir Path cacheDirectory) {
        served.put("/upstream/model.onnx", TAMPERED);

        assertThatThrownBy(() -> EmbeddingModelFiles.load(manifest(), download(cacheDirectory)))
                .isInstanceOf(EmbeddingModelChecksumException.class)
                .hasMessageContaining("model.onnx")
                .hasMessageContaining(base() + "/upstream/model.onnx")
                .hasMessageContaining("expected " + sha256(MODEL))
                .hasMessageContaining(sha256(TAMPERED));
        assertThat(requests.stream().filter("/upstream/model.onnx"::equals)).hasSize(1);
    }

    @Test
    void aRefusedDownloadIsNeverKept(@TempDir Path cacheDirectory) throws IOException {
        served.put("/upstream/model.onnx", TAMPERED);

        assertThatThrownBy(() -> EmbeddingModelFiles.load(manifest(), download(cacheDirectory)))
                .isInstanceOf(EmbeddingModelChecksumException.class);

        try (var kept = Files.walk(cacheDirectory)) {
            assertThat(kept.filter(Files::isRegularFile).map(path -> path.getFileName().toString()))
                    .doesNotContain("model.onnx");
        }
    }

    @Test
    void aDownloadLongerThanThePinnedSizeIsRefusedLikeAWrongChecksum(@TempDir Path cacheDirectory) {
        served.put("/upstream/tokenizer.json", "the-tokenizer-and-then-some".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> EmbeddingModelFiles.load(manifest(), download(cacheDirectory)))
                .isInstanceOf(EmbeddingModelChecksumException.class)
                .hasMessageContaining("tokenizer.json");
        assertThat(requests.stream().filter("/upstream/tokenizer.json"::equals)).hasSize(1);
    }

    @Test
    void transportFailuresAreRetriedBeforeTheDownloadSucceeds(@TempDir Path cacheDirectory) throws IOException {
        statuses.put("/upstream/model.onnx", List.of(503, 429));

        EmbeddingModelFiles files = EmbeddingModelFiles.load(manifest(), download(cacheDirectory));

        assertThat(files.model()).isEqualTo(MODEL);
        assertThat(requests.stream().filter("/upstream/model.onnx"::equals)).hasSize(3);
    }

    @Test
    void anUnreachableSourceIsATransportFailureAndNotAChecksumFailure(@TempDir Path cacheDirectory) {
        statuses.put("/upstream/model.onnx", List.of(503, 503, 503));

        assertThatThrownBy(() -> EmbeddingModelFiles.load(manifest(), download(cacheDirectory)))
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(EmbeddingModelChecksumException.class)
                .hasMessageContaining(base() + "/upstream/model.onnx")
                .hasMessageContaining("after 3 attempts");
    }

    @Test
    void aMirrorServesTheFilesByNameAndTheChecksumsStillApply(@TempDir Path cacheDirectory) throws IOException {
        served.put("/mirror/model.onnx", MODEL);
        served.put("/mirror/tokenizer.json", TOKENIZER);
        var source = new EmbeddingModelFiles.Download(cacheDirectory, Optional.of(URI.create(base() + "/mirror/")), FAST);

        EmbeddingModelFiles files = EmbeddingModelFiles.load(manifest(), source);

        assertThat(files.model()).isEqualTo(MODEL);
        assertThat(requests).containsExactlyInAnyOrder("/mirror/model.onnx", "/mirror/tokenizer.json");
    }

    @Test
    void aMirrorWithoutATrailingSlashServesTheSameFiles(@TempDir Path cacheDirectory) throws IOException {
        served.put("/mirror/model.onnx", MODEL);
        served.put("/mirror/tokenizer.json", TOKENIZER);
        var source = new EmbeddingModelFiles.Download(cacheDirectory, Optional.of(URI.create(base() + "/mirror")), FAST);

        EmbeddingModelFiles.load(manifest(), source);

        assertThat(requests).containsExactlyInAnyOrder("/mirror/model.onnx", "/mirror/tokenizer.json");
    }

    @Test
    void aMirrorServingADifferentFileIsRefused(@TempDir Path cacheDirectory) {
        served.put("/mirror/model.onnx", TAMPERED);
        served.put("/mirror/tokenizer.json", TOKENIZER);
        var source = new EmbeddingModelFiles.Download(cacheDirectory, Optional.of(URI.create(base() + "/mirror")), FAST);

        assertThatThrownBy(() -> EmbeddingModelFiles.load(manifest(), source))
                .isInstanceOf(EmbeddingModelChecksumException.class)
                .hasMessageContaining(base() + "/mirror/model.onnx");
    }

    @Test
    void aKeptFileThatNoLongerVerifiesIsDownloadedAgain(@TempDir Path cacheDirectory) throws IOException {
        EmbeddingModelFiles.load(manifest(), download(cacheDirectory));
        Files.write(cacheDirectory.resolve("model.onnx"), TAMPERED);

        EmbeddingModelFiles files = EmbeddingModelFiles.load(manifest(), download(cacheDirectory));

        assertThat(files.model()).isEqualTo(MODEL);
        assertThat(Files.readAllBytes(cacheDirectory.resolve("model.onnx"))).isEqualTo(MODEL);
    }

    @Test
    void filesAnEarlierReleaseDownloadedAreUsedWhenTheyVerify(@TempDir Path cacheDirectory) throws IOException {
        Path model = cacheDirectory.resolve("d5769837-23ea-3f7c-a3e3-ded3412df4f4").resolve("model.onnx");
        Path tokenizer = cacheDirectory.resolve("4d42ba07-cb22-352f-bb44-beccc8c8c0b7").resolve("tokenizer.json");
        Files.createDirectories(model.getParent());
        Files.createDirectories(tokenizer.getParent());
        Files.write(model, MODEL);
        Files.write(tokenizer, TOKENIZER);

        EmbeddingModelFiles files = EmbeddingModelFiles.load(manifest(), download(cacheDirectory));

        assertThat(files.model()).isEqualTo(MODEL);
        assertThat(files.tokenizer()).isEqualTo(TOKENIZER);
        assertThat(requests).isEmpty();
    }

    @Test
    void aFileFromAnEarlierReleaseThatDoesNotVerifyIsIgnored(@TempDir Path cacheDirectory) throws IOException {
        Path model = cacheDirectory.resolve("d5769837-23ea-3f7c-a3e3-ded3412df4f4").resolve("model.onnx");
        Files.createDirectories(model.getParent());
        Files.write(model, TAMPERED);

        EmbeddingModelFiles files = EmbeddingModelFiles.load(manifest(), download(cacheDirectory));

        assertThat(files.model()).isEqualTo(MODEL);
    }

    @Test
    void aLocalDirectoryIsReadWithoutAnyNetworkCall(@TempDir Path directory) throws IOException {
        Files.write(directory.resolve("model.onnx"), MODEL);
        Files.write(directory.resolve("tokenizer.json"), TOKENIZER);

        EmbeddingModelFiles files = EmbeddingModelFiles.load(manifest(), new EmbeddingModelFiles.LocalDirectory(directory));

        assertThat(files.model()).isEqualTo(MODEL);
        assertThat(files.tokenizer()).isEqualTo(TOKENIZER);
        assertThat(requests).isEmpty();
    }

    @Test
    void aLocalDirectoryWinsOverAMirrorWhichIsNeverContacted(@TempDir Path directory, @TempDir Path cacheDirectory)
            throws IOException {
        Files.write(directory.resolve("model.onnx"), MODEL);
        Files.write(directory.resolve("tokenizer.json"), TOKENIZER);
        var settings = new EmbeddingModelSettings(
                true, false, Optional.of(directory), Optional.of(UNROUTABLE), cacheDirectory, Duration.ofSeconds(30));

        long started = System.nanoTime();
        EmbeddingModelFiles files = EmbeddingModelFiles.load(manifest(), settings.source());

        assertThat(files.model()).isEqualTo(MODEL);
        assertThat(Duration.ofNanos(System.nanoTime() - started))
                .as("reaching for the unroutable mirror would hang until its connect timeout")
                .isLessThan(Duration.ofSeconds(5));
        assertThat(requests).isEmpty();
    }

    @Test
    void aLocalDirectoryMissingAFileSaysWhichFileAndWhichSetting(@TempDir Path directory) throws IOException {
        Files.write(directory.resolve("tokenizer.json"), TOKENIZER);

        assertThatThrownBy(() -> EmbeddingModelFiles.load(manifest(), new EmbeddingModelFiles.LocalDirectory(directory)))
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(EmbeddingModelChecksumException.class)
                .hasMessageContaining(directory.resolve("model.onnx").toString())
                .hasMessageContaining("AETHER_CACHE_EMBEDDING_MODEL_DIR");
        assertThat(requests).isEmpty();
    }

    @Test
    void aLocalFileWithTheWrongChecksumIsRefused(@TempDir Path directory) throws IOException {
        Files.write(directory.resolve("model.onnx"), TAMPERED);
        Files.write(directory.resolve("tokenizer.json"), TOKENIZER);

        assertThatThrownBy(() -> EmbeddingModelFiles.load(manifest(), new EmbeddingModelFiles.LocalDirectory(directory)))
                .isInstanceOf(EmbeddingModelChecksumException.class)
                .hasMessageContaining(directory.resolve("model.onnx").toString())
                .hasMessageContaining("expected " + sha256(MODEL));
        assertThat(requests).isEmpty();
    }

    @Test
    void aLocalFileStillBeingCopiedIsNotThereYetRatherThanRefused(@TempDir Path directory) throws IOException {
        Files.write(directory.resolve("model.onnx"), Arrays.copyOf(MODEL, MODEL.length - 3));
        Files.write(directory.resolve("tokenizer.json"), TOKENIZER);

        assertThatThrownBy(() -> EmbeddingModelFiles.load(manifest(), new EmbeddingModelFiles.LocalDirectory(directory)))
                .as("a checksum refusal is never retried, and a copy in progress must be")
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(EmbeddingModelChecksumException.class)
                .hasMessageContaining(directory.resolve("model.onnx").toString())
                .hasMessageContaining((MODEL.length - 3) + " of " + MODEL.length + " bytes");
    }

    @Test
    void aShortLocalFileThatHasStoppedChangingIsRefusedNotWaitedFor(@TempDir Path directory) throws IOException {
        Path model = directory.resolve("model.onnx");
        Files.write(model, Arrays.copyOf(MODEL, MODEL.length - 3));
        Files.setLastModifiedTime(model, FileTime.from(Instant.now().minus(Duration.ofMinutes(10))));
        Files.write(directory.resolve("tokenizer.json"), TOKENIZER);

        assertThatThrownBy(() -> EmbeddingModelFiles.load(manifest(), new EmbeddingModelFiles.LocalDirectory(directory)))
                .as("a truncated file, a Git LFS pointer or a saved error page is the wrong file, not a copy in progress")
                .isInstanceOf(EmbeddingModelChecksumException.class)
                .hasMessageContaining(model.toString())
                .hasMessageContaining("Nothing was loaded");
    }

    @Test
    void withoutALocalDirectoryTheSettingsChooseTheDownloadWithItsMirror(@TempDir Path cacheDirectory) {
        var settings = new EmbeddingModelSettings(
                true, false, Optional.empty(), Optional.of(UNROUTABLE), cacheDirectory, Duration.ofSeconds(30));

        assertThat(settings.source()).isEqualTo(new EmbeddingModelFiles.Download(
                cacheDirectory, Optional.of(UNROUTABLE), RetryingModelResource.RetryPolicy.DEFAULT));
    }
}
