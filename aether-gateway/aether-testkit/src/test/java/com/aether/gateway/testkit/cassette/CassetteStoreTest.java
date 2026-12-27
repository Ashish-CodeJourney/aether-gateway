package com.aether.gateway.testkit.cassette;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Where cassettes are kept: a directory of JSON files, or memory. */
class CassetteStoreTest {

    @TempDir
    Path root;

    private static List<String> filesUnder(Path directory) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(Files::isRegularFile).map(file -> directory.relativize(file).toString().replace('\\', '/')).sorted().toList();
        }
    }

    @Test
    void aDirectoryStoreKeepsEachCassetteInItsOwnJsonFile() throws IOException {
        CassetteStore store = CassetteStore.directory(root);

        store.write("RefundAssistantTest/answersARefundQuestion", "{\"version\": 1}\n");

        assertThat(root.resolve("RefundAssistantTest/answersARefundQuestion.json")).hasContent("{\"version\": 1}\n");
        assertThat(store.read("RefundAssistantTest/answersARefundQuestion")).contains("{\"version\": 1}\n");
        assertThat(store.locate("RefundAssistantTest/answersARefundQuestion"))
                .isEqualTo(root.toAbsolutePath().resolve("RefundAssistantTest/answersARefundQuestion.json").toString());
        assertThat(filesUnder(root)).containsExactly("RefundAssistantTest/answersARefundQuestion.json");
    }

    @Test
    void aCassetteThatWasNeverWrittenIsAbsent() {
        assertThat(CassetteStore.directory(root.resolve("not-created-yet")).read("missing")).isEmpty();
        assertThat(CassetteStore.inMemory().read("missing")).isEmpty();
    }

    @Test
    void aCassetteMissingFromAResourcesDirectoryIsReadFromTheClasspath() {
        Path whereTheWorkingDirectoryIsNotTheModule = root.resolve("src/test/resources/aether-cassettes");
        CassetteStore store = CassetteStore.directory(whereTheWorkingDirectoryIsNotTheModule);

        assertThat(store.read(Recorded.SAMPLE)).contains(Recorded.resource(Recorded.SAMPLE));
        assertThat(store.locate(Recorded.SAMPLE)).isEqualTo("classpath:aether-cassettes/sample/order-lookup.json");
        assertThat(store.read("sample/no-such-cassette")).isEmpty();
        assertThat(store.locate("sample/no-such-cassette"))
                .isEqualTo(whereTheWorkingDirectoryIsNotTheModule.toAbsolutePath().resolve("sample/no-such-cassette.json").toString());
        assertThat(store.searched("sample/no-such-cassette"))
                .isEqualTo(whereTheWorkingDirectoryIsNotTheModule.toAbsolutePath().resolve("sample/no-such-cassette.json")
                        + " or on the classpath as aether-cassettes/sample/no-such-cassette.json");
    }

    @Test
    void theClasspathCounterpartIsTheDirectoryBelowResources() {
        assertThat(CassetteStore.directory(root.resolve("src/test/resources/aether-cassettes/sample")).read("order-lookup"))
                .contains(Recorded.resource(Recorded.SAMPLE));
        assertThat(CassetteStore.directory(root.resolve("src/integrationTest/resources")).read("aether-cassettes/sample/order-lookup"))
                .contains(Recorded.resource(Recorded.SAMPLE));
    }

    @Test
    void aDirectoryThatIsNotUnderResourcesHasNoClasspathCounterpart() {
        CassetteStore store = CassetteStore.directory(root.resolve("aether-cassettes"));

        assertThat(store.read(Recorded.SAMPLE)).isEmpty();
        assertThat(store.searched(Recorded.SAMPLE)).isEqualTo(store.locate(Recorded.SAMPLE))
                .isEqualTo(root.toAbsolutePath().resolve("aether-cassettes/sample/order-lookup.json").toString());
        assertThat(CassetteStore.inMemory().searched("a/b")).isEqualTo("a/b (in memory)");
    }

    @Test
    void theFileInTheDirectoryWinsOverTheClasspathAndWritingAlwaysGoesToTheDirectory() throws IOException {
        Path directory = root.resolve("src/test/resources/aether-cassettes");
        CassetteStore store = CassetteStore.directory(directory);

        store.write(Recorded.SAMPLE, "recorded again");

        assertThat(directory.resolve("sample/order-lookup.json")).hasContent("recorded again");
        assertThat(store.read(Recorded.SAMPLE)).contains("recorded again");
        assertThat(store.locate(Recorded.SAMPLE)).isEqualTo(directory.toAbsolutePath().resolve("sample/order-lookup.json").toString());
        assertThat(filesUnder(root)).containsExactly("src/test/resources/aether-cassettes/sample/order-lookup.json");
    }

    @Test
    void writingReplacesTheCassetteAndLeavesNoTemporaryFileBehind() throws IOException {
        CassetteStore store = CassetteStore.directory(root);

        store.write("a", "first");
        store.write("a", "second");

        assertThat(store.read("a")).contains("second");
        assertThat(filesUnder(root)).containsExactly("a.json");
    }

    @Test
    void aReaderNeverSeesAHalfWrittenCassette() throws Exception {
        CassetteStore store = CassetteStore.directory(root);
        List<String> versions = IntStream.range(0, 6).mapToObj(writer -> String.valueOf((char) ('a' + writer)).repeat(400_000)).toList();
        Set<String> torn = ConcurrentHashMap.newKeySet();
        AtomicBoolean writing = new AtomicBoolean(true);
        store.write("shared", versions.get(0));
        ExecutorService threads = Executors.newFixedThreadPool(versions.size() + 1);
        try {
            Future<?> reader = threads.submit(() -> {
                while (writing.get()) {
                    String seen = store.read("shared").orElse("");
                    if (!versions.contains(seen)) {
                        torn.add(seen.length() + " characters");
                    }
                }
            });
            List<Future<?>> writers = versions.stream()
                    .<Future<?>>map(version -> threads.submit(() -> IntStream.range(0, 25).forEach(round -> store.write("shared", version))))
                    .toList();
            for (Future<?> writer : writers) {
                writer.get(60, TimeUnit.SECONDS);
            }
            writing.set(false);
            reader.get(60, TimeUnit.SECONDS);
        } finally {
            threads.shutdownNow();
        }

        assertThat(torn).isEmpty();
        assertThat(filesUnder(root)).containsExactly("shared.json");
    }

    @Test
    void aFailedWriteKeepsTheOldCassetteAndCleansUp() throws IOException {
        CassetteStore store = CassetteStore.directory(root);
        Files.createDirectories(root.resolve("taken.json").resolve("child"));

        assertThatThrownBy(() -> store.write("taken", "content"))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageStartingWith("Could not write cassette " + root.toAbsolutePath().resolve("taken.json"));
        try (Stream<Path> entries = Files.list(root)) {
            assertThat(entries.map(entry -> entry.getFileName().toString())).containsExactly("taken.json");
        }
    }

    @Test
    void aNameCannotLeaveTheStore() {
        CassetteStore directory = CassetteStore.directory(root);
        CassetteStore memory = CassetteStore.inMemory();

        Stream.of("../outside", "a/../../outside", "/etc/passwd", "", "a//b", "a/", "C:\\cassettes\\a", "what?").forEach(name -> {
            assertThatThrownBy(() -> directory.write(name, "x")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> directory.read(name)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> memory.write(name, "x")).isInstanceOf(IllegalArgumentException.class);
        });
        assertThatThrownBy(() -> directory.read("../outside"))
                .hasMessage("Invalid cassette name \"../outside\": a name is a relative path such as \"RefundTest/answers\", "
                        + "with segments separated by \"/\", no \".\" or \"..\" segment and none of \\ : * ? \" < > |");
    }

    @Test
    void anInMemoryStoreKeepsCassettesForTheLifeOfTheObject() {
        CassetteStore store = CassetteStore.inMemory();

        store.write("a/b", "content");

        assertThat(store.read("a/b")).contains("content");
        assertThat(store.locate("a/b")).isEqualTo("a/b (in memory)");
        assertThat(CassetteStore.inMemory().read("a/b")).isEmpty();
    }
}
