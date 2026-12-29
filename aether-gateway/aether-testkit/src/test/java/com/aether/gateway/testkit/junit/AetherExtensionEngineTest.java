package com.aether.gateway.testkit.junit;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.junit.platform.testkit.engine.EngineTestKit;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.testkit.engine.EventConditions.finishedWithFailure;
import static org.junit.platform.testkit.engine.TestExecutionResultConditions.instanceOf;
import static org.junit.platform.testkit.engine.TestExecutionResultConditions.message;

/**
 * Runs fixture test classes through the real JUnit engine to check what
 * the extension does around a test: isolation under parallel execution,
 * clean-up, and the errors for a test that uses it wrongly.
 */
class AetherExtensionEngineTest {

    private static EngineExecutionResults run(Class<?> fixture) {
        return EngineTestKit.engine("junit-jupiter")
                .selectors(selectClass(fixture))
                .configurationParameter(Fixture.PARAMETER, "true")
                .configurationParameter("junit.jupiter.execution.parallel.enabled", "true")
                .configurationParameter("junit.jupiter.execution.parallel.mode.default", "concurrent")
                .configurationParameter("junit.jupiter.execution.parallel.config.strategy", "fixed")
                .configurationParameter("junit.jupiter.execution.parallel.config.fixed.parallelism", "4")
                .execute();
    }

    @Fixture
    @AetherTest
    static class TestsInParallel {

        static final int TESTS = 16;
        static final CyclicBarrier ALL_SCRIPTED = new CyclicBarrier(4);
        static final Set<String> THREADS = ConcurrentHashMap.newKeySet();
        static final Set<AetherTestGateway> GATEWAYS = ConcurrentHashMap.newKeySet();
        static final Set<MockLlm> MOCKS = ConcurrentHashMap.newKeySet();

        @RepeatedTest(TESTS)
        void seesOnlyItsOwnScriptAndCalls(RepetitionInfo repetition, AetherTestGateway gateway, @AetherMock("primary") MockLlm primary)
                throws Exception {
            String mine = "answer for test " + repetition.getCurrentRepetition();
            primary.alwaysReplies(mine);
            THREADS.add(Thread.currentThread().getName());
            GATEWAYS.add(gateway);
            MOCKS.add(primary);

            ALL_SCRIPTED.await(30, TimeUnit.SECONDS);

            assertThat(gateway.chat("gpt-4o", "question " + repetition.getCurrentRepetition()).text()).isEqualTo(mine);
            assertThat(gateway.calls()).hasSize(1);
            assertThat(primary.requests()).hasSize(1);
            assertThat(primary.lastRequest().messages().get(0).content()).isEqualTo("question " + repetition.getCurrentRepetition());
        }
    }

    @Test
    void testsRunningInParallelEachGetTheirOwnGatewayAndMocks() {
        EngineExecutionResults results = run(TestsInParallel.class);

        results.testEvents().assertStatistics(stats -> stats.started(TestsInParallel.TESTS).succeeded(TestsInParallel.TESTS));
        assertThat(TestsInParallel.THREADS).hasSizeGreaterThan(1);
        assertThat(TestsInParallel.GATEWAYS).hasSize(TestsInParallel.TESTS);
        assertThat(TestsInParallel.MOCKS).hasSize(TestsInParallel.TESTS);
    }

    @Fixture
    @AetherTest
    static class LeaksItsGateway {

        static final AtomicReference<AetherTestGateway> LEAKED = new AtomicReference<>();

        @Test
        void keepsTheGateway(AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
            primary.alwaysReplies("hi");
            gateway.chat("gpt-4o", "hello");
            LEAKED.set(gateway);
        }
    }

    @Test
    void theGatewayIsClosedWhenItsTestEnds() {
        run(LeaksItsGateway.class).testEvents().assertStatistics(stats -> stats.succeeded(1));

        assertThatThrownBy(() -> LeaksItsGateway.LEAKED.get().chat("gpt-4o", "again"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("This test gateway is closed.");
    }

    @Fixture
    @AetherTest
    static class SwallowsAnUnmatchedRequest {

        @Test
        void catchesEverything(AetherTestGateway gateway) {
            try {
                gateway.chat("gpt-4o", "nobody scripted an answer for this");
            } catch (Throwable swallowed) {
                // what an application's catch-all error handling would do
            }
        }
    }

    @Test
    void aSwallowedUnmatchedRequestStillFailsTheTest() {
        run(SwallowsAnUnmatchedRequest.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                instanceOf(AssertionError.class),
                message(text -> text.startsWith("A MockLlm received a request that no scripted rule matches, and the test did not fail on it.")
                        && text.contains("MockLlm \"primary\" received a chat request that no scripted rule matches.")
                        && text.contains("user: \"nobody scripted an answer for this\""))));
    }

    @Fixture
    @AetherTest
    static class AsksForAnUnknownMock {

        @Test
        void wantsABackup(@AetherMock("backup") MockLlm backup) {
        }
    }

    @Test
    void askingForAMockTheGatewayDoesNotHaveNamesTheOnesItHas() {
        run(AsksForAnUnknownMock.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                message(text -> text.contains("@AetherMock(\"backup\") names no mock provider of this test's gateway. "
                        + "No mock provider named \"backup\" in this gateway. Mock providers: [fallback, primary]. "
                        + "Add it with @AetherTest(providers = {...}) or in an @AetherConfigure method."))));
    }

    @Fixture
    @AetherTest
    static class ForgetsTheAnnotation {

        @Test
        void wantsSomeMock(MockLlm unnamed) {
        }
    }

    @Test
    void aMockParameterWithoutANameSaysHowToNameIt() {
        run(ForgetsTheAnnotation.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                message(text -> text.contains("A MockLlm parameter needs @AetherMock(\"provider-name\") to say which provider it is. "
                        + "Declared providers: [primary, fallback]."))));
    }

    @Fixture
    @AetherTest
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    static class SharesOneInstanceAndUsesFields {

        AetherTestGateway gateway;

        @Test
        void usesTheField() {
        }
    }

    @Test
    void fieldInjectionIsRefusedWhenTestsShareOneInstance() {
        run(SharesOneInstanceAndUsesFields.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                message(text -> text.contains("@AetherTest cannot inject fields when the test class uses @TestInstance(PER_CLASS): "
                        + "tests would share the fields while each has its own gateway. "
                        + "Take AetherTestGateway and @AetherMock MockLlm as method parameters instead."))));
    }

    @Fixture
    @AetherTest
    static class InjectsIntoItsConstructor {

        InjectsIntoItsConstructor(AetherTestGateway gateway) {
        }

        @Test
        void neverRuns() {
        }
    }

    @Test
    void constructorInjectionIsRefusedWithAdvice() {
        assertThat(run(InjectsIntoItsConstructor.class).allEvents().failed().stream()
                .map(event -> event.getRequiredPayload(org.junit.platform.engine.TestExecutionResult.class).getThrowable().orElseThrow())
                .map(Throwable::getMessage))
                .anySatisfy(text -> assertThat(text).contains(
                        "@AetherTest state belongs to one test: take AetherTestGateway and @AetherMock MockLlm as parameters of a test, "
                                + "@BeforeEach or @AfterEach method, or as instance fields, not in a constructor or a @BeforeAll/@AfterAll method."));
    }

    @Fixture
    @AetherTest
    static class AnnotatesTheWrongFieldType {

        @AetherMock("primary")
        String notAMock;

        @Test
        void neverRuns() {
        }
    }

    @Test
    void anAetherMockFieldMustBeAMockLlm() {
        run(AnnotatesTheWrongFieldType.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(
                message(text -> text.contains("@AetherMock field notAMock must be a non-static, non-final MockLlm"))));
    }
}
