package com.aether.gateway.testkit.junit;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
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
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.reporting.ReportEntry;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.junit.platform.testkit.engine.EngineTestKit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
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
    @AetherReplay(cassette = "sample")
    static class ReplaysACheckedInCassette {

        @Test
        @AetherReplay(cassette = "sample/order-lookup")
        void replaysFromTheClasspath(AetherTestGateway gateway) {
            assertThat(gateway.chat("gpt-4o", "Cancel order 42").text()).isEqualTo("Order 42 is cancelled.");
        }

        @Test
        void hasNoCassetteAnywhere(AetherTestGateway gateway) {
        }
    }

    @Test
    void replayFindsACassetteOnTheClasspathWhenTheWorkingDirectoryIsNotTheModules() {
        Path directory = cassettes.resolve("not-the-module/src/test/resources/aether-cassettes");

        EngineExecutionResults results = run(ReplaysACheckedInCassette.class, Map.of("aether.testkit.cassettes.dir", directory.toString()));

        results.testEvents().assertStatistics(stats -> stats.succeeded(1).failed(1));
        results.testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                instanceOf(CassetteNotFoundException.class),
                message(text -> text.startsWith("No cassette \"sample/hasNoCassetteAnywhere\" at "
                        + directory.toAbsolutePath().resolve("sample/hasNoCassetteAnywhere.json")
                        + " or on the classpath as aether-cassettes/sample/hasNoCassetteAnywhere.json.\n"))));
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class)
    static class ReportsWhereItRecorded {

        @Test
        void asksTheProvider(AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "Can I get a refund?");
        }
    }

    @Test
    void aRecordingRunReportsTheAbsolutePathItWroteEachCassetteTo() {
        EngineExecutionResults results = record(ReportsWhereItRecorded.class);

        assertThat(results.testEvents().reportingEntryPublished().stream()
                .map(event -> event.getRequiredPayload(ReportEntry.class).getKeyValuePairs()))
                .containsExactly(Map.of("aether-testkit", "Recorded cassette \"AetherReplayEngineTest.ReportsWhereItRecorded/asksTheProvider\" to "
                        + cassettes.toAbsolutePath().resolve("AetherReplayEngineTest.ReportsWhereItRecorded/asksTheProvider.json")));
        assertThat(replay(ReportsWhereItRecorded.class).testEvents().reportingEntryPublished().count()).isZero();
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class)
    static class OverloadsATestMethod {

        @Test
        void asks(AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "one");
        }

        @Test
        void asks(AetherTestGateway gateway, CassetteSession session) {
            gateway.chat("gpt-4o", "two");
        }

        @Test
        void asksSomethingElse(AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "three");
        }
    }

    @Test
    void overloadedTestMethodsDoNotSilentlyShareACassette() throws IOException {
        EngineExecutionResults results = record(OverloadsATestMethod.class);

        results.testEvents().assertStatistics(stats -> stats.succeeded(1).failed(2));
        results.testEvents().assertThatEvents().haveExactly(2, finishedWithFailure(
                instanceOf(ExtensionConfigurationException.class),
                message("AetherReplayEngineTest.OverloadsATestMethod has 2 test methods named \"asks\", and they would share the cassette "
                        + "\"AetherReplayEngineTest.OverloadsATestMethod/asks\". Name a cassette for each: @AetherReplay(cassette = \"...\") on the method.")));
        assertThat(cassetteFiles()).containsExactly("AetherReplayEngineTest.OverloadsATestMethod/asksSomethingElse.json");
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class)
    static class NamesACassetteForEachOverload {

        @Test
        @AetherReplay(cassette = "overloads/alone", live = ScriptedLive.class)
        void asks(AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "one");
        }

        @Test
        @AetherReplay(cassette = "overloads/with-session", live = ScriptedLive.class)
        void asks(AetherTestGateway gateway, CassetteSession session) {
            gateway.chat("gpt-4o", "two");
        }
    }

    @Test
    void overloadedTestMethodsCanEachNameTheirCassette() throws IOException {
        record(NamesACassetteForEachOverload.class).testEvents().assertStatistics(stats -> stats.succeeded(2));
        replay(NamesACassetteForEachOverload.class).testEvents().assertStatistics(stats -> stats.succeeded(2));

        assertThat(cassetteFiles()).containsExactly("overloads/alone.json", "overloads/with-session.json");
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class)
    static class AsksOncePerArgument {

        @ParameterizedTest
        @ValueSource(strings = {"refund", "delivery", "invoice"})
        void asksAbout(String topic, AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "Tell me about my " + topic);
        }
    }

    @Test
    void aParameterizedTestHasOneCassettePerInvocationNumberedInOrder() throws IOException {
        record(AsksOncePerArgument.class).testEvents().assertStatistics(stats -> stats.succeeded(3));
        replay(AsksOncePerArgument.class).testEvents().assertStatistics(stats -> stats.succeeded(3));

        assertThat(cassetteFiles()).containsExactly(
                "AetherReplayEngineTest.AsksOncePerArgument/asksAbout-1.json",
                "AetherReplayEngineTest.AsksOncePerArgument/asksAbout-2.json",
                "AetherReplayEngineTest.AsksOncePerArgument/asksAbout-3.json");
        assertThat(Files.readString(cassettes.resolve("AetherReplayEngineTest.AsksOncePerArgument/asksAbout-2.json")))
                .contains("\"content\": \"Tell me about my delivery\"");
    }

    @Fixture
    static class NamesTheCassetteOfAParameterizedTest {

        @ParameterizedTest
        @ValueSource(strings = {"red", "blue"})
        @AetherReplay(cassette = "colours", live = ScriptedLive.class)
        void asksAbout(String colour, AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "Tell me about " + colour);
        }
    }

    @Test
    void aNamedCassetteOfAParameterizedTestHasOneFilePerInvocationToo() throws IOException {
        record(NamesTheCassetteOfAParameterizedTest.class).testEvents().assertStatistics(stats -> stats.succeeded(2));
        replay(NamesTheCassetteOfAParameterizedTest.class).testEvents().assertStatistics(stats -> stats.succeeded(2));

        assertThat(cassetteFiles()).containsExactly("colours-1.json", "colours-2.json");
    }

    @Fixture
    @ParameterizedClass
    @ValueSource(strings = {"en", "de"})
    @AetherReplay(live = ScriptedLive.class)
    static class RunsOncePerLanguage {

        @Parameter
        String language;

        @Test
        void greets(AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "Greet me in " + language);
        }

        @RepeatedTest(2)
        void greetsAgain(AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "Greet me again in " + language);
        }
    }

    @Test
    void aParameterizedClassHasOneCassettePerClassInvocationAndTest() throws IOException {
        record(RunsOncePerLanguage.class).testEvents().assertStatistics(stats -> stats.succeeded(6));
        replay(RunsOncePerLanguage.class).testEvents().assertStatistics(stats -> stats.succeeded(6));

        assertThat(cassetteFiles()).containsExactly(
                "AetherReplayEngineTest.RunsOncePerLanguage/greets-1.json",
                "AetherReplayEngineTest.RunsOncePerLanguage/greets-2.json",
                "AetherReplayEngineTest.RunsOncePerLanguage/greetsAgain-1-1.json",
                "AetherReplayEngineTest.RunsOncePerLanguage/greetsAgain-1-2.json",
                "AetherReplayEngineTest.RunsOncePerLanguage/greetsAgain-2-1.json",
                "AetherReplayEngineTest.RunsOncePerLanguage/greetsAgain-2-2.json");
        assertThat(Files.readString(cassettes.resolve("AetherReplayEngineTest.RunsOncePerLanguage/greets-2.json")))
                .contains("\"content\": \"Greet me in de\"");
    }

    /** A live provider that takes real time to answer, which is what a recording measures. */
    public static class SlowLive implements LiveProviders {
        @Override
        public ProviderAdapter create(String providerName) {
            MockLlm answers = MockLlm.named(providerName).alwaysReplies("slow answer");
            return new ProviderAdapter() {
                @Override
                public String providerName() {
                    return providerName;
                }

                @Override
                public ProviderResponse invoke(ChatCompletionRequest request) {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    return answers.invoke(request);
                }

                @Override
                public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                    return answers.invokeStreaming(request);
                }
            };
        }
    }

    @Fixture
    @AetherReplay(live = SlowLive.class, timings = true)
    static class RecordsAndReplaysTimings {

        static final Set<Duration> REPLAYED = ConcurrentHashMap.newKeySet();

        @Test
        void asksASlowProvider(AetherTestGateway gateway, CassetteSession session) {
            gateway.chat("gpt-4o", "Take your time");
            if (!session.recording()) {
                REPLAYED.add(gateway.lastCall().duration());
            }
        }
    }

    @Test
    void timingsAreRecordedAndSpentOnTheGatewaysClockWhenAskedFor() throws IOException {
        RecordsAndReplaysTimings.REPLAYED.clear();

        record(RecordsAndReplaysTimings.class).testEvents().assertStatistics(stats -> stats.succeeded(1));
        replay(RecordsAndReplaysTimings.class).testEvents().assertStatistics(stats -> stats.succeeded(1));

        assertThat(Files.readString(cassettes.resolve("AetherReplayEngineTest.RecordsAndReplaysTimings/asksASlowProvider.json"))).contains("\"latencyMs\": ");
        assertThat(RecordsAndReplaysTimings.REPLAYED).singleElement().satisfies(spent -> assertThat(spent).isGreaterThanOrEqualTo(Duration.ofMillis(20)));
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

    public static class SaysItsKey implements LiveProviders {
        @Override
        public ProviderAdapter create(String providerName) {
            return new ProviderAdapter() {
                @Override
                public String providerName() {
                    return providerName;
                }

                @Override
                public ProviderResponse invoke(ChatCompletionRequest request) {
                    throw new AssertionError("no such key: " + SECRET_KEY.substring(8, 30));
                }

                @Override
                public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                    throw new AssertionError("no such key: " + SECRET_KEY);
                }
            };
        }

        @Override
        public List<String> secrets() {
            return List.of(SECRET_KEY);
        }
    }

    @Fixture
    @AetherReplay(live = SaysItsKey.class)
    static class MeetsAnAdapterThatSaysItsKey {
        @Test
        void asksTheProvider(AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "hi");
        }
    }

    @Test
    void aRecordingRunThatFailsDoesNotTellAKey() {
        run(MeetsAnAdapterThatSaysItsKey.class, Map.of("aether.testkit.mode", "record", "aether.testkit.record-in-ci", "true"))
                .testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(instanceOf(AssertionError.class), message("no such key: [SECRET_1]")));
    }

    public static class KnowsAnAddress implements LiveProviders {
        @Override
        public ProviderAdapter create(String providerName) {
            return MockLlm.named(providerName).alwaysReplies("Mail bob@example.com");
        }
    }

    @Fixture
    @AetherReplay(live = KnowsAnAddress.class)
    static class SeesTheRecordedAnswer {
        @Test
        void asksTheProvider(AetherTestGateway gateway) {
            assertThat(gateway.chat("gpt-4o", "Who?").text()).isEqualTo("Mail [EMAIL_1]");
        }
    }

    @Test
    void aTestSeesWhileRecordingWhatItWillSeeOnReplay() {
        run(SeesTheRecordedAnswer.class, Map.of("aether.testkit.mode", "record", "aether.testkit.record-in-ci", "true"))
                .testEvents().assertStatistics(stats -> stats.succeeded(1));
        run(SeesTheRecordedAnswer.class, Map.of()).testEvents().assertStatistics(stats -> stats.succeeded(1));
    }

    /** Knows two customers whose addresses look the same once they are masked. */
    public static class KnowsTwoAddresses implements LiveProviders {
        static final List<List<String>> ASKED = new CopyOnWriteArrayList<>();

        static List<List<String>> askedToGoOnWithAnna() {
            return ASKED.stream().filter(texts -> texts.size() > 1 && texts.getFirst().contains("Anna")).toList();
        }

        @Override
        public ProviderAdapter create(String providerName) {
            return new ProviderAdapter() {
                @Override
                public String providerName() {
                    return providerName;
                }

                @Override
                public ProviderResponse invoke(ChatCompletionRequest request) {
                    List<String> texts = request.messages().stream().map(ChatMessage::content).toList();
                    ASKED.add(texts);
                    String answer = "Mail " + (texts.getFirst().contains("Anna") ? "anna" : "bert") + "@example.com";
                    return new ProviderResponse.Completion(new ChatCompletionResponse("1", "chat.completion", 0, request.model(),
                            List.of(new ChatCompletionChoice(0, ChatMessage.assistant(answer), "stop")), null));
                }

                @Override
                public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                    throw new UnsupportedOperationException();
                }
            };
        }
    }

    private static ChatCompletionRequest goingOn(String customer, ChatMessage earlier) {
        return new ChatCompletionRequest("gpt-4o", List.of(ChatMessage.user(customer), earlier, ChatMessage.user("Go on")), false);
    }

    @Fixture
    @AetherReplay(live = KnowsTwoAddresses.class)
    static class SendsBackTheMessageItWasGiven {
        @Test
        void goesOn(AetherTestGateway gateway) {
            gateway.chat("gpt-4o", "I am Bert");
            ChatMessage toAnna = gateway.chat("gpt-4o", "I am Anna").completion().choices().getFirst().message();
            gateway.chat("gpt-4o", "I am Bert");
            gateway.chat(goingOn("I am Anna", toAnna));
        }
    }

    @Test
    void aProviderGetsItsOwnWordsBackForTheMessageTheTestWasGiven() {
        record(SendsBackTheMessageItWasGiven.class).testEvents().assertStatistics(stats -> stats.succeeded(1));

        List<List<String>> goneOn = KnowsTwoAddresses.askedToGoOnWithAnna();
        assertThat(goneOn).containsExactly(List.of("I am Anna", "Mail anna@example.com", "Go on"));
        replay(SendsBackTheMessageItWasGiven.class).testEvents().assertStatistics(stats -> stats.succeeded(1));
        assertThat(KnowsTwoAddresses.askedToGoOnWithAnna()).isEqualTo(goneOn);
    }

    @Fixture
    @AetherReplay(live = KnowsTwoAddresses.class)
    static class SendsBackOnlyTheText {
        @Test
        void goesOn(AetherTestGateway gateway) {
            gateway.chat(goingOn("I am Anna", ChatMessage.assistant(gateway.chat("gpt-4o", "I am Anna").text())));
        }
    }

    @Test
    void aMaskedAnswerThatComesBackAsTextFailsTheRecording() throws IOException {
        record(SendsBackOnlyTheText.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                instanceOf(AssertionError.class), message(text -> text.contains("message object") && !text.contains("example.com"))));
        assertThat(cassetteFiles()).isEmpty();
    }

    @Fixture
    @AetherReplay(live = KnowsTwoAddresses.class)
    static class ShowsAnExample {
        @Test
        void asks(AetherTestGateway gateway) {
            gateway.chat(goingOn("I am Bert", ChatMessage.assistant("Hold the button [DOC_1].")));
        }
    }

    @Test
    void anExampleWithAMarkOfItsOwnIsNoMaskedAnswer() {
        record(ShowsAnExample.class).testEvents().assertStatistics(stats -> stats.succeeded(1));
    }
}
