package com.aether.gateway.testkit.junit;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.UnmatchedRequestError;
import com.aether.gateway.testkit.VirtualClock;
import com.aether.gateway.testkit.cassette.CassetteMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.junit.platform.testkit.engine.EngineTestKit;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.testkit.engine.EventConditions.finishedWithFailure;
import static org.junit.platform.testkit.engine.TestExecutionResultConditions.message;

/**
 * Runs fixture classes through the real JUnit engine for what a test
 * class may ask of the extension: requests it means to leave unscripted,
 * and a method that configures the gateway.
 */
class ConfiguredGatewayEngineTest {

    @TempDir
    Path cassettes;

    private EngineExecutionResults run(Class<?> fixture) {
        return EngineTestKit.engine("junit-jupiter")
                .selectors(selectClass(fixture))
                .configurationParameter(Fixture.PARAMETER, "true")
                .configurationParameter("aether.testkit.cassettes.dir", cassettes.toString())
                .configurationParameter("aether.testkit.record-in-ci", "true")
                .execute();
    }

    @Fixture
    @AetherTest
    static class ExpectsAnUnmatchedRequest {

        @Test
        void assertsTheError(AetherTestGateway gateway) {
            gateway.expectUnmatchedRequests();

            assertThatThrownBy(() -> gateway.chat("gpt-4o", "nobody scripted this")).isInstanceOf(UnmatchedRequestError.class);
        }
    }

    @Test
    void aTestThatExpectsAnUnmatchedRequestPassesWhenOneCame() {
        run(ExpectsAnUnmatchedRequest.class).testEvents().assertStatistics(stats -> stats.succeeded(1));
    }

    @Fixture
    @AetherTest
    static class ExpectsOneThatNeverComes {

        @Test
        void scriptsEverything(AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
            gateway.expectUnmatchedRequests();
            primary.alwaysReplies("scripted after all");

            gateway.chat("gpt-4o", "hello");
        }
    }

    @Test
    void aTestThatExpectsAnUnmatchedRequestFailsWhenNoneCame() {
        run(ExpectsOneThatNeverComes.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(message(
                "The test called expectUnmatchedRequests(), but every request a MockLlm received matched a scripted rule.")));
    }

    @Fixture
    @AetherTest
    static class ConfiguresWithoutABuilder {

        @AetherConfigure
        void setUp(AetherTestGateway gateway) {
        }

        @Test
        void neverRuns(AetherTestGateway gateway) {
        }
    }

    @Fixture
    @AetherTest
    static class ReturnsAGateway {

        @AetherConfigure
        AetherTestGateway setUp(AetherTestGateway.Builder gateway) {
            return gateway.build();
        }

        @Test
        void neverRuns(AetherTestGateway gateway) {
        }
    }

    @Test
    void aConfigureMethodOfTheWrongShapeIsRefusedWithTheRightOne() {
        run(ConfiguresWithoutABuilder.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(message(text -> text.contains(
                "@AetherConfigure method setUp must take one AetherTestGateway.Builder and return nothing: "
                        + "@AetherConfigure void setUp(AetherTestGateway.Builder gateway)"))));
        run(ReturnsAGateway.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(message(text -> text.contains(
                "@AetherConfigure method setUp must take one AetherTestGateway.Builder and return nothing"))));
    }

    public static class ScriptedLive implements LiveProviders {

        @Override
        public MockLlm create(String providerName) {
            return MockLlm.named(providerName).alwaysReplies("live answer from " + providerName);
        }
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class, mode = CassetteMode.RECORD)
    static class ReplacesTheClockOfACassette {

        @AetherConfigure
        void setUp(AetherTestGateway.Builder gateway) {
            gateway.clock(new VirtualClock());
        }

        @Test
        void neverRuns(AetherTestGateway gateway) {
        }
    }

    @Fixture
    @AetherReplay(live = ScriptedLive.class, mode = CassetteMode.RECORD)
    static class ConfiguresARecordedGateway {

        @AetherConfigure
        void setUp(AetherTestGateway.Builder gateway) {
            gateway.route("support", "fallback");
        }

        @Test
        void goesWhereTheRouteSays(AetherTestGateway gateway) {
            org.assertj.core.api.Assertions.assertThat(gateway.chat("support", "hello").servedBy()).contains("fallback");
        }
    }

    @Test
    void aReplayedGatewayIsConfiguredTooExceptForTheClockItsCassetteRunsOn() {
        run(ConfiguresARecordedGateway.class).testEvents().assertStatistics(stats -> stats.succeeded(1));
        run(ReplacesTheClockOfACassette.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(message(text -> text.contains(
                "@AetherConfigure cannot set the clock of a test with @AetherReplay: its cassette's timings run on the gateway's own clock."))));
    }
}
