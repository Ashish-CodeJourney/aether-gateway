package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.router.routing.GlobalTimeouts;
import com.aether.gateway.router.routing.ResilienceSettings;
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

    /** The starter's column is read from the settings the starter and the gateway run on, so the guide cannot fall behind them. */
    @Test
    void theGuidesTableStatesTheseDefaultsAndTheStarters() throws IOException {
        CircuitSettings circuit = CircuitSettings.forTests();
        ResilienceSettings starter = ResilienceSettings.DEFAULTS;
        UpstreamTimeouts limits = GlobalTimeouts.of(null, null, null, null, null, null);

        assertThat(circuit).isEqualTo(new CircuitSettings(2, 2, 100, Duration.ofSeconds(5), 1));
        assertThat(guideRow("Timeout budget of one call")).containsExactly(minutes(UpstreamTimeouts.DEFAULTS.request()), minutes(limits.request()));
        assertThat(guideRow("Limit on one attempt")).containsExactly(minutes(UpstreamTimeouts.DEFAULTS.response()), minutes(limits.response()));
        assertThat(guideRow("Retries per provider")).containsExactly("0", "" + starter.retriesPerProvider());
        assertThat(guideRow("Backoff before a retry")).containsExactly(
                "none", "random, up to " + starter.backoffBase().multipliedBy(2).toMillis() + " ms before the first");
        assertThat(guideRow("Longest `Retry-After` wait honoured")).containsExactly(
                longestWaitHonoured().toSeconds() + " seconds on the virtual clock", starter.maxRetryAfterWait().toSeconds() + " seconds");
        assertThat(guideRow("Circuit opens")).containsExactly(
                "after " + circuit.minimumNumberOfCalls() + " failures in a row",
                "at " + starter.breakerFailureRate() + "% failures over the last " + starter.breakerWindow()
                        + " calls, once there were " + starter.breakerMinimumCalls());
        assertThat(guideRow("Circuit stays open")).containsExactly(
                circuit.openFor().toSeconds() + " seconds on the virtual clock", starter.breakerOpenTime().toSeconds() + " seconds");
        assertThat(guideRow("Calls that close it again")).containsExactly("" + circuit.halfOpenProbes(), "" + starter.breakerHalfOpenCalls());
    }

    /** The longest wait after which a gateway on which nothing was set asks the only provider again. */
    private static Duration longestWaitHonoured() {
        return Stream.iterate(Duration.ofSeconds(1), wait -> wait.compareTo(Duration.ofSeconds(60)) <= 0, wait -> wait.plusSeconds(1))
                .filter(wait -> {
                    MockLlm busy = MockLlm.named("busy");
                    busy.when(RequestMatchers.anyRequest()).thenFail(Failure.rateLimited(wait)).thenReply("back again");
                    return AetherTestGateway.builder().provider(busy).maxRetriesPerProvider(1).build().chat("gpt-4o", "hello").succeeded();
                })
                .reduce(Duration.ZERO, (shorter, longer) -> longer);
    }

    @Test
    void theCircuitSettingsNamedAfterTheStarterAreTheStarters() {
        ResilienceSettings starter = ResilienceSettings.DEFAULTS;

        assertThat(CircuitSettings.starterDefaults()).isEqualTo(new CircuitSettings(starter.breakerWindow(), starter.breakerMinimumCalls(),
                starter.breakerFailureRate(), starter.breakerOpenTime(), starter.breakerHalfOpenCalls()));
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
