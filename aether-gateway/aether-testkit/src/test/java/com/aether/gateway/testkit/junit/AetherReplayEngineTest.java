package com.aether.gateway.testkit.junit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.cassette.Cassette;
import com.aether.gateway.testkit.cassette.CassetteMode;
import com.aether.gateway.testkit.cassette.CassetteNotFoundException;
import com.aether.gateway.testkit.cassette.CassetteSecretException;
import com.aether.gateway.testkit.cassette.CassetteSession;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtensionConfigurationException;
import org.junit.jupiter.api.extension.ParameterResolutionException;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.junit.platform.testkit.engine.EngineTestKit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.testkit.engine.EventConditions.finishedWithFailure;
import static org.junit.platform.testkit.engine.TestExecutionResultConditions.instanceOf;
import static org.junit.platform.testkit.engine.TestExecutionResultConditions.message;

/**
 * Runs fixture classes through the real JUnit engine to check what
 * {@code @AetherReplay} does around a test: where a cassette goes, when
 * it is written, and that recording only happens when asked for.
 */
class AetherReplayEngineTest {

    private static final String SECRET_KEY = "sk-proj-Zx9Qw7Er5Ty3Ui1Op0As8Df6Gh4Jk2Lz";

    @TempDir
    Path cassettes;

    private EngineExecutionResults run(Class<?> fixture, Map<String, String> settings) {
        EngineTestKit.Builder engine = EngineTestKit.engine("junit-jupiter")
                .selectors(selectClass(fixture))
                .configurationParameter(Fixture.PARAMETER, "true")
                .configurationParameter("aether.testkit.cassettes.dir", cassettes.toString())
                .configurationParameter("aether.testkit.record-in-ci", "true")
                .configurationParameter("junit.jupiter.execution.parallel.enabled", "true")
                .configurationParameter("junit.jupiter.execution.parallel.mode.default", "concurrent")
                .configurationParameter("junit.jupiter.execution.parallel.config.strategy", "fixed")
                .configurationParameter("junit.jupiter.execution.parallel.config.fixed.parallelism", "4");
        settings.forEach(engine::configurationParameter);
        return engine.execute();
    }

    private EngineExecutionResults record(Class<?> fixture) {
        return run(fixture, Map.of("aether.testkit.mode", "record"));
    }

    private EngineExecutionResults replay(Class<?> fixture) {
        return run(fixture, Map.of());
    }

    private List<String> cassetteFiles() throws IOException {
        try (Stream<Path> files = Files.walk(cassettes)) {
            return files.filter(Files::isRegularFile).map(file -> cassettes.relativize(file).toString().replace('\\', '/')).sorted().toList();
        }
    }

    /** Stands in for the real adapters a project would create. */
    public static class ScriptedLive implements LiveProviders {

        @Override
        public ProviderAdapter create(String providerName) {
            return MockLlm.named(providerName).alwaysReplies("live answer from " + providerName);
        }

        @Override
        public List<String> secrets() {
            return List.of(SECRET_KEY);
        }
    }

    /** Used by one fixture only, so its count is not disturbed by the other tests of this class running in parallel. */
    public static class CountedLive extends ScriptedLive {

        static final AtomicInteger CREATED = new AtomicInteger();

        public CountedLive() {
            CREATED.incrementAndGet();
        }
    }

    @Fixture
    @AetherReplay(live = CountedLive.class)
    static class RecordsThenReplays {

        @Test
        void asksTheProvider(AetherTestGateway gateway, CassetteSession session) {
            assertThat(gateway.chat("gpt-4o", "Can I get a refund?").text()).isEqualTo("live answer from primary");
            assertThat(session.name()).isEqualTo("AetherReplayEngineTest.RecordsThenReplays/asksTheProvider");
        }
    }

    @Test
    void aTestRecordsOnlyWhenAskedAndReplaysOtherwise() throws IOException {
        CountedLive.CREATED.set(0);

        replay(RecordsThenReplays.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                instanceOf(CassetteNotFoundException.class),
                message(text -> text.startsWith("No cassette \"AetherReplayEngineTest.RecordsThenReplays/asksTheProvider\" at "
                        + cassettes.toAbsolutePath().resolve("AetherReplayEngineTest.RecordsThenReplays/asksTheProvider.json")))));
        assertThat(CountedLive.CREATED).hasValue(0);
        assertThat(cassetteFiles()).isEmpty();

        record(RecordsThenReplays.class).testEvents().assertStatistics(stats -> stats.succeeded(1));
        assertThat(CountedLive.CREATED).hasValue(1);
        assertThat(cassetteFiles()).containsExactly("AetherReplayEngineTest.RecordsThenReplays/asksTheProvider.json");

        replay(RecordsThenReplays.class).testEvents().assertStatistics(stats -> stats.succeeded(1));
        assertThat(CountedLive.CREATED).hasValue(1);
    }

    public static class CountedWhenMissing extends ScriptedLive {

        static final AtomicInteger CREATED = new AtomicInteger();

        public CountedWhenMissing() {
            CREATED.incrementAndGet();
        }
    }

    @Fixture
    @AetherReplay(live = CountedWhenMissing.class)
    static class RecordsWhatIsMissing {

        @Test
        void asksTheProvider(AetherTestGateway gateway) {
            assertThat(gateway.chat("gpt-4o", "Can I get a refund?").text()).isEqualTo("live answer from primary");
        }
    }

    @Test
    void recordMissingRecordsATestWithoutACassetteAndOnlyReplaysOneThatHasIt() throws IOException {
        CountedWhenMissing.CREATED.set(0);

        run(RecordsWhatIsMissing.class, Map.of("aether.testkit.mode", "record-missing")).testEvents().assertStatistics(stats -> stats.succeeded(1));
        assertThat(cassetteFiles()).hasSize(1);
        assertThat(CountedWhenMissing.CREATED).hasValue(1);

        run(RecordsWhatIsMissing.class, Map.of("aether.testkit.mode", "record-missing")).testEvents().assertStatistics(stats -> stats.succeeded(1));
        assertThat(CountedWhenMissing.CREATED).hasValue(1);
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class, mode = CassetteMode.RECORD)
    static class AsksToRecordInItsAnnotation {

        @Test
        void asksTheProvider(AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "Can I get a refund?");
        }
    }

    @Test
    void theModeOnTheCommandLineWinsOverTheAnnotation() throws IOException {
        run(AsksToRecordInItsAnnotation.class, Map.of("aether.testkit.mode", "replay")).testEvents()
                .assertThatEvents().haveExactly(1, finishedWithFailure(instanceOf(CassetteNotFoundException.class)));
        assertThat(cassetteFiles()).isEmpty();

        replay(AsksToRecordInItsAnnotation.class).testEvents().assertStatistics(stats -> stats.succeeded(1));
        assertThat(cassetteFiles()).hasSize(1);
    }

    @Fixture
    @AetherReplay
    static class RecordsWithoutLiveProviders {

        @Test
        void asksTheProvider(AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "Can I get a refund?");
        }
    }

    @Test
    void recordingNeedsLiveProviders() throws IOException {
        record(RecordsWithoutLiveProviders.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                instanceOf(ExtensionConfigurationException.class),
                message(text -> text.contains("Recording cassette \"AetherReplayEngineTest.RecordsWithoutLiveProviders/asksTheProvider\" needs "
                        + "the real providers. Set @AetherReplay(live = ...) to a class with a public no-argument constructor that implements "
                        + "LiveProviders and creates the adapter for each of [primary, fallback]."))));
        assertThat(cassetteFiles()).isEmpty();
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class)
    static class FailsWhileRecording {

        @Test
        void assertsSomethingWrong(AetherTestGateway gateway) {
            assertThat(gateway.chat("gpt-4o", "Can I get a refund?").text()).isEqualTo("something else");
        }
    }

    @Test
    void aFailedTestDoesNotLeaveACassetteBehind() throws IOException {
        record(FailsWhileRecording.class).testEvents().assertStatistics(stats -> stats.failed(1));

        assertThat(cassetteFiles()).isEmpty();
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class)
    static class SendsAKeyThatCannotBeMasked {

        @Test
        void namesAToolParameterAfterTheKey(AetherTestGateway gateway) {
            gateway.chat(new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Call the API")), false, null,
                    List.of("{\"type\":\"function\",\"function\":{\"name\":\"call\",\"parameters\":{\"" + SECRET_KEY + "\":{\"type\":\"string\"}}}}")));
        }
    }

    @Test
    void aRecordingThatWouldHoldASecretFailsTheTestAndWritesNothing() throws IOException {
        record(SendsAKeyThatCannotBeMasked.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                instanceOf(CassetteSecretException.class),
                message(text -> text.contains("was not written: it would contain a secret") && !text.contains(SECRET_KEY))));
        assertThat(cassetteFiles()).isEmpty();
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class)
    static class SwallowsAMismatch {

        static final AtomicInteger RUNS = new AtomicInteger();

        @Test
        void asksSomethingElseTheSecondTime(AetherTestGateway gateway) {
            String question = RUNS.incrementAndGet() == 1 ? "Can I get a refund?" : "Delete my account";
            try {
                gateway.chat("gpt-4o", question);
            } catch (Throwable swallowed) {
                // what an application's catch-all error handling would do
            }
        }
    }

    @Test
    void aSwallowedMismatchStillFailsTheTest() {
        SwallowsAMismatch.RUNS.set(0);
        record(SwallowsAMismatch.class).testEvents().assertStatistics(stats -> stats.succeeded(1));

        replay(SwallowsAMismatch.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                instanceOf(AssertionError.class),
                message(text -> text.startsWith("A request matched no recording in the cassette, and the test did not fail on it. Was the error caught?")
                        && text.contains("recorded: \"Can I get a refund?\"") && text.contains("received: \"Delete my account\""))));
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class)
    static class TestsInParallel {

        static final int TESTS = 12;
        static final Set<String> THREADS = ConcurrentHashMap.newKeySet();
        static final Set<CassetteSession> SESSIONS = ConcurrentHashMap.newKeySet();

        @RepeatedTest(TESTS)
        void asksItsOwnQuestion(RepetitionInfo repetition, AetherTestGateway gateway, CassetteSession session) {
            THREADS.add(Thread.currentThread().getName());
            SESSIONS.add(session);

            assertThat(gateway.chat("gpt-4o", "question " + repetition.getCurrentRepetition()).text()).isEqualTo("live answer from primary");
            assertThat(session.interactions()).hasSize(1);
        }
    }

    @Test
    void testsRunningInParallelEachGetTheirOwnSessionAndCassette() throws IOException {
        TestsInParallel.THREADS.clear();
        TestsInParallel.SESSIONS.clear();

        record(TestsInParallel.class).testEvents().assertStatistics(stats -> stats.started(TestsInParallel.TESTS).succeeded(TestsInParallel.TESTS));
        replay(TestsInParallel.class).testEvents().assertStatistics(stats -> stats.started(TestsInParallel.TESTS).succeeded(TestsInParallel.TESTS));

        assertThat(TestsInParallel.THREADS).hasSizeGreaterThan(1);
        assertThat(TestsInParallel.SESSIONS).hasSize(2 * TestsInParallel.TESTS);
        assertThat(cassetteFiles()).hasSize(TestsInParallel.TESTS)
                .contains("AetherReplayEngineTest.TestsInParallel/asksItsOwnQuestion-1.json", "AetherReplayEngineTest.TestsInParallel/asksItsOwnQuestion-12.json");
        assertThat(Cassette.parse(Files.readString(cassettes.resolve("AetherReplayEngineTest.TestsInParallel/asksItsOwnQuestion-7.json"))).toJson())
                .contains("\"content\": \"question 7\"");
    }

    @Fixture
    @AetherTest(providers = "openai")
    @AetherReplay(cassette = "refunds", live = ScriptedLive.class, ignore = "temperature", matchProvider = true, excludeFields = "response.id")
    static class ConfiguresItsCassette {

        static final AtomicInteger RUNS = new AtomicInteger();

        @Test
        void usesTheClassDirectory(AetherTestGateway gateway, CassetteSession session) {
            double temperature = RUNS.incrementAndGet() / 10.0;
            assertThat(gateway.chat(new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Can I get a refund?")), false, temperature,
                    List.of())).text()).isEqualTo("live answer from openai");
            assertThat(session.name()).isEqualTo("refunds/usesTheClassDirectory");
        }

        @Test
        @AetherReplay(cassette = "shared/happy-path", live = ScriptedLive.class)
        void namesItsCassette(AetherTestGateway gateway, CassetteSession session) {
            gateway.chat("gpt-4o", "Can I get a refund?");
            assertThat(session.name()).isEqualTo("shared/happy-path");
        }

        @Nested
        class Inner {
            @Test
            void inheritsTheSettings(AetherTestGateway gateway, CassetteSession session) {
                gateway.chat("gpt-4o", "Can I get a refund?");
                assertThat(session.name()).isEqualTo("refunds/inheritsTheSettings");
            }
        }
    }

    @Test
    void theAnnotationNamesTheCassetteAndCarriesMatchingAndRedactionOptions() throws IOException {
        ConfiguresItsCassette.RUNS.set(0);

        record(ConfiguresItsCassette.class).testEvents().assertStatistics(stats -> stats.succeeded(3));
        replay(ConfiguresItsCassette.class).testEvents().assertStatistics(stats -> stats.succeeded(3));

        assertThat(cassetteFiles()).containsExactly("refunds/inheritsTheSettings.json", "refunds/usesTheClassDirectory.json", "shared/happy-path.json");
        assertThat(Files.readString(cassettes.resolve("refunds/usesTheClassDirectory.json")))
                .contains("\"provider\": \"openai\"").contains("\"id\": \"[REDACTED]\"");
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class)
    static class AsksForAMock {

        @Test
        void scriptsAProvider(@AetherMock("primary") MockLlm primary) {
        }
    }

    @Test
    void aMockCannotBeInjectedIntoAReplayTest() {
        record(AsksForAMock.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                instanceOf(ParameterResolutionException.class),
                message(text -> text.contains("@AetherMock(\"primary\") cannot be used with @AetherReplay: "
                        + "this test's providers answer from a cassette, so there is no MockLlm to script."))));
    }

    @Fixture
    @AetherTest
    static class AsksForASessionWithoutReplay {

        @Test
        void takesASession(CassetteSession session) {
        }
    }

    @Test
    void aSessionParameterNeedsTheAnnotation() {
        replay(AsksForASessionWithoutReplay.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                instanceOf(ParameterResolutionException.class),
                message(text -> text.contains("A CassetteSession parameter needs @AetherReplay on the test method or its class."))));
    }

    public static class MisnamesItsAdapters implements LiveProviders {
        @Override
        public ProviderAdapter create(String providerName) {
            return MockLlm.named("openai");
        }
    }

    @Fixture
    @AetherReplay(live = MisnamesItsAdapters.class)
    static class GetsAnAdapterWithAnotherName {

        @Test
        void asksTheProvider(AetherTestGateway gateway) {
        }
    }

    @Test
    void aLiveAdapterMustCarryTheNameItWasAskedFor() {
        record(GetsAnAdapterWithAnotherName.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                message(text -> text.contains("MisnamesItsAdapters.create(\"primary\") returned an adapter named \"openai\"; "
                        + "it must return the adapter for the provider it was asked for."))));
    }
}
