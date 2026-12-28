package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** What a test gateway does when a test sets nothing, and that the guide's table of defaults says the same. */
class TestGatewayDefaultsTest {

    private static MockLlm timingOutAfter(String name, Duration duration) {
        return MockLlm.named(name).alwaysFails(Failure.timeout(duration));
    }

    @Test
    void aThirtySecondTimeoutFailsOver() {
        AetherTestGateway gateway = AetherTestGateway.of(
                timingOutAfter("primary", Duration.ofSeconds(30)), MockLlm.named("fallback").alwaysReplies("in time"));

        assertThat(gateway.chat("gpt-4o", "hello").text()).isEqualTo("in time");
    }

    @Test
    void oneCallHasTenMinutesAcrossItsAttemptsAsInProduction() {
        MockLlm withinTheBudget = MockLlm.named("third").alwaysReplies("with two minutes left");
        AetherTestGateway enough = AetherTestGateway.of(
                timingOutAfter("first", Duration.ofMinutes(4)), timingOutAfter("second", Duration.ofMinutes(4)), withinTheBudget);
        MockLlm neverTried = MockLlm.named("fourth").alwaysReplies("too late");
        AetherTestGateway tooSlow = AetherTestGateway.of(
                timingOutAfter("first", Duration.ofMinutes(4)), timingOutAfter("second", Duration.ofMinutes(4)),
                timingOutAfter("third", Duration.ofMinutes(4)), neverTried);

        assertThat(enough.chat("gpt-4o", "hello").text()).isEqualTo("with two minutes left");
        assertThat(tooSlow.chat("gpt-4o", "hello").error().orElseThrow().errorCode()).isEqualTo("provider_timeout");
        assertThat(neverTried.callCount()).isZero();
        assertThat(UpstreamTimeouts.DEFAULTS.request()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void aProviderIsTriedOnceAndACircuitOpensAfterTwoFailuresInARow() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
        AetherTestGateway gateway = AetherTestGateway.of(primary, MockLlm.named("fallback").alwaysReplies("ok"));

        gateway.chat("gpt-4o", "1");
        assertThat(primary.callCount()).isEqualTo(1);
        gateway.chat("gpt-4o", "2");
        gateway.chat("gpt-4o", "3");

        assertThat(primary.callCount()).isEqualTo(2);
    }

    @Test
    void theGuidesTableStatesTheseDefaults() throws IOException {
        CircuitSettings circuit = CircuitSettings.forTests();
        CircuitSettings starter = CircuitSettings.starterDefaults();

        assertThat(circuit).isEqualTo(new CircuitSettings(2, 2, 100, Duration.ofSeconds(5), 1));
        assertThat(guideRow("Timeout budget of one call"))
                .containsExactly(minutes(UpstreamTimeouts.DEFAULTS.request()), minutes(UpstreamTimeouts.DEFAULTS.request()));
        assertThat(guideRow("Limit on one attempt"))
                .containsExactly(minutes(UpstreamTimeouts.DEFAULTS.response()), minutes(UpstreamTimeouts.DEFAULTS.response()));
        assertThat(guideRow("Retries per provider")).containsExactly("0", "1");
        assertThat(guideRow("Wait before a retry")).containsExactly("none", "random, up to 60 ms before the first");
        assertThat(guideRow("Circuit opens")).containsExactly(
                "after " + circuit.minimumNumberOfCalls() + " failures in a row",
                "at " + starter.failureRatePercent() + "% failures over the last " + starter.slidingWindowSize()
                        + " calls, once there were " + starter.minimumNumberOfCalls());
        assertThat(guideRow("Circuit stays open")).containsExactly(
                circuit.openFor().toSeconds() + " seconds on the virtual clock", starter.openFor().toSeconds() + " seconds");
        assertThat(guideRow("Calls that close it again")).containsExactly(
                "" + circuit.halfOpenProbes(), "" + starter.halfOpenProbes());
    }

    private static String minutes(Duration duration) {
        return duration.toMinutes() + " minutes";
    }

    private static List<String> guideRow(String setting) throws IOException {
        Path guide = Stream.iterate(Path.of("").toAbsolutePath(), Path::getParent)
                .map(directory -> directory.resolve("docs/guides/testkit.md"))
                .filter(Files::exists)
                .findFirst()
                .orElseThrow();
        String row = Files.readAllLines(guide).stream()
                .filter(line -> line.startsWith("| " + setting + " "))
                .findFirst()
                .orElseThrow(() -> new AssertionError("docs/guides/testkit.md has no row \"" + setting + "\" in its table of defaults"));
        return Stream.of(row.split("\\|")).map(String::strip).skip(2).limit(2).toList();
    }
}
