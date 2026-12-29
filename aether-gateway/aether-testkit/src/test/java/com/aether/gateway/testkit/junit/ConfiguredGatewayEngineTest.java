package com.aether.gateway.testkit.junit;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.UnmatchedRequestError;
import com.aether.gateway.testkit.VirtualClock;
import com.aether.gateway.testkit.cassette.CassetteMode;
import org.junit.jupiter.api.Nested;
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

    @Fixture
    @AetherTest
    static class MisspellsAProviderItAdded {

        @AetherConfigure
        void setUp(AetherTestGateway.Builder gateway) {
            gateway.provider(MockLlm.named("spare"));
        }

        @Test
        void neverRuns(@AetherMock("spar") MockLlm spare) {
        }
    }

    @Test
    void anUnknownMockIsToldEveryNameTheGatewayHasAddedOnesToo() {
        run(MisspellsAProviderItAdded.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(message(text -> text.contains(
                "@AetherMock(\"spar\") names no mock provider of this test's gateway. No mock provider named \"spar\" in this gateway. "
                        + "Mock providers: [fallback, primary, spare]. Add it with @AetherTest(providers = {...}) or in an @AetherConfigure method."))));
    }

    @Fixture
    @AetherTest
    static class AddsAProviderThatIsThere {

        @AetherConfigure
        void setUp(AetherTestGateway.Builder gateway) {
            gateway.providers(MockLlm.named("primary"));
        }

        @Test
        void neverRuns(AetherTestGateway gateway) {
        }
    }

    @Test
    void aProviderIsAddedToThoseTheAnnotationNamesAndNeverReplacesOne() {
        run(AddsAProviderThatIsThere.class).testEvents().assertThatEvents().haveExactly(1, finishedWithFailure(message(text -> text.contains(
                "Two providers are named \"primary\"; provider names must be unique"))));
    }

    @Fixture
    @AetherTest
    static class HasANestedClassWithOtherProviders {

        @AetherConfigure
        void setUp(AetherTestGateway.Builder gateway) {
            gateway.maxRetriesPerProvider(1);
        }

        @Nested
        @AetherTest(providers = "only")
        class OnOneProvider {

            @Test
            void isSetUpByTheEnclosingClassToo(AetherTestGateway gateway, @AetherMock("only") MockLlm only) {
                only.alwaysFails(Failure.serviceUnavailable());
                gateway.chat("gpt-4o", "hello");
                org.assertj.core.api.Assertions.assertThat(only.callCount()).isEqualTo(2);
            }
        }
    }

    @Test
    void theConfigureMethodOfTheEnclosingClassRunsForANestedClassWithProvidersOfItsOwn() {
        run(HasANestedClassWithOtherProviders.class).testEvents().assertStatistics(stats -> stats.succeeded(1));
    }

    @Fixture
    @AetherTest
    static class ExpectsOneAndGetsTwo {

        @Test
        void sendsTwo(AetherTestGateway gateway) {
            gateway.expectUnmatchedRequests();

            assertThatThrownBy(() -> gateway.chat("gpt-4o", "one")).isInstanceOf(UnmatchedRequestError.class);
            assertThatThrownBy(() -> gateway.chat("gpt-4o", "another")).isInstanceOf(UnmatchedRequestError.class);
        }
    }

    @Test
    void everyUnmatchedRequestOfATestThatExpectsThemIsAccepted() {
        run(ExpectsOneAndGetsTwo.class).testEvents().assertStatistics(stats -> stats.succeeded(1));
    }
}
