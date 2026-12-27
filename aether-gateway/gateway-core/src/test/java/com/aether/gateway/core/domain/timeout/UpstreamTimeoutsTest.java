package com.aether.gateway.core.domain.timeout;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UpstreamTimeoutsTest {

    private static UpstreamTimeouts defaultsWith(UpstreamLimit limit, Duration value) {
        return UpstreamTimeouts.DEFAULTS.with(TimeoutOverrides.of(Map.of(limit, value)));
    }

    @Test
    void theDefaultsBoundEveryPartOfACallWithoutCuttingOffASlowModel() {
        UpstreamTimeouts defaults = UpstreamTimeouts.DEFAULTS;

        assertThat(defaults.connect()).isEqualTo(Duration.ofSeconds(5));
        assertThat(defaults.response()).isEqualTo(Duration.ofMinutes(5));
        assertThat(defaults.firstChunk()).isEqualTo(Duration.ofMinutes(5));
        assertThat(defaults.streamIdle()).isEqualTo(Duration.ofMinutes(2));
        assertThat(defaults.request()).isEqualTo(Duration.ofMinutes(10));
        assertThat(defaults.batchTransfer()).isEqualTo(Duration.ofMinutes(30));
    }

    @Test
    void anOverrideReplacesOnlyTheLimitsItNames() {
        UpstreamTimeouts resolved = UpstreamTimeouts.DEFAULTS.with(TimeoutOverrides.of(Map.of(
                UpstreamLimit.RESPONSE, Duration.ofSeconds(20),
                UpstreamLimit.STREAM_IDLE, Duration.ofSeconds(15))));

        assertThat(resolved).isEqualTo(new UpstreamTimeouts(
                Duration.ofSeconds(5), Duration.ofSeconds(20), Duration.ofMinutes(5), Duration.ofSeconds(15), Duration.ofMinutes(10)));
    }

    @Test
    void noOverridesLeavesTheLimitsAsTheyWere() {
        assertThat(UpstreamTimeouts.DEFAULTS.with(TimeoutOverrides.NONE)).isEqualTo(UpstreamTimeouts.DEFAULTS);
        assertThat(TimeoutOverrides.NONE.isEmpty()).isTrue();
    }

    @Test
    void aLaterOverrideWinsOverAnEarlierOneLimitByLimit() {
        TimeoutOverrides provider = TimeoutOverrides.of(Map.of(
                UpstreamLimit.RESPONSE, Duration.ofMinutes(10), UpstreamLimit.FIRST_CHUNK, Duration.ofMinutes(4)));
        TimeoutOverrides route = TimeoutOverrides.of(Map.of(UpstreamLimit.RESPONSE, Duration.ofSeconds(30)));

        UpstreamTimeouts resolved = UpstreamTimeouts.DEFAULTS.with(provider).with(route);

        assertThat(resolved.response()).isEqualTo(Duration.ofSeconds(30));
        assertThat(resolved.firstChunk()).isEqualTo(Duration.ofMinutes(4));
    }

    @Test
    void wideningRaisesALimitToTheLongestValueAndNeverLowersOne() {
        TimeoutOverrides longestAnyRouteAsksFor = TimeoutOverrides.of(Map.of(
                UpstreamLimit.RESPONSE, Duration.ofMinutes(10), UpstreamLimit.STREAM_IDLE, Duration.ofSeconds(5)));

        UpstreamTimeouts widened = UpstreamTimeouts.DEFAULTS.atLeast(longestAnyRouteAsksFor);

        assertThat(widened.response()).isEqualTo(Duration.ofMinutes(10));
        assertThat(widened.streamIdle()).isEqualTo(Duration.ofMinutes(2));
        assertThat(widened.connect()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void theLongestOfTwoSetsOfOverridesKeepsTheLongerValueOfEachLimit() {
        TimeoutOverrides fast = TimeoutOverrides.of(Map.of(UpstreamLimit.RESPONSE, Duration.ofSeconds(20)));
        TimeoutOverrides slow = TimeoutOverrides.of(Map.of(
                UpstreamLimit.RESPONSE, Duration.ofMinutes(10), UpstreamLimit.FIRST_CHUNK, Duration.ofMinutes(3)));

        TimeoutOverrides longest = fast.longestOf(slow);

        assertThat(longest.get(UpstreamLimit.RESPONSE)).contains(Duration.ofMinutes(10));
        assertThat(longest.get(UpstreamLimit.FIRST_CHUNK)).contains(Duration.ofMinutes(3));
        assertThat(longest.get(UpstreamLimit.CONNECT)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(UpstreamLimit.class)
    void aLimitOfZeroIsRefusedByName(UpstreamLimit limit) {
        assertThatThrownBy(() -> defaultsWith(limit, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("timeouts." + limit.key())
                .hasMessageContaining("longer than zero");
    }

    @ParameterizedTest
    @EnumSource(UpstreamLimit.class)
    void aNegativeLimitIsRefusedByName(UpstreamLimit limit) {
        assertThatThrownBy(() -> defaultsWith(limit, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("timeouts." + limit.key());
    }

    @ParameterizedTest
    @EnumSource(UpstreamLimit.class)
    void aLimitLongerThanAnHourIsRefusedAsAProbableUnitMistake(UpstreamLimit limit) {
        assertThatThrownBy(() -> defaultsWith(limit, Duration.ofHours(1).plusMillis(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("timeouts." + limit.key())
                .hasMessageContaining("at most 1h");
    }

    @Test
    void exactlyOneHourAndOneMillisecondAreTheWidestValuesAllowed() {
        assertThat(defaultsWith(UpstreamLimit.RESPONSE, Duration.ofHours(1)).response()).isEqualTo(Duration.ofHours(1));
        assertThat(defaultsWith(UpstreamLimit.CONNECT, Duration.ofMillis(1)).connect()).isEqualTo(Duration.ofMillis(1));
    }

    @Test
    void aMissingLimitIsRefusedByName() {
        assertThatThrownBy(() -> new UpstreamTimeouts(null, Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("timeouts.connect");
    }

    @Test
    void aBatchTransferHasALimitOfItsOwnThatAnOverrideCanReplace() {
        UpstreamTimeouts limits = defaultsWith(UpstreamLimit.BATCH_TRANSFER, Duration.ofMinutes(45));

        assertThat(limits.batchTransfer()).isEqualTo(Duration.ofMinutes(45));
        assertThat(limits.response()).isEqualTo(UpstreamTimeouts.DEFAULTS.response());
        assertThat(new UpstreamTimeouts(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1),
                Duration.ofSeconds(1)).batchTransfer()).isEqualTo(UpstreamTimeouts.DEFAULTS.batchTransfer());
    }

    @Test
    void readsEachLimitByName() {
        UpstreamTimeouts defaults = UpstreamTimeouts.DEFAULTS;

        assertThat(defaults.get(UpstreamLimit.CONNECT)).isEqualTo(defaults.connect());
        assertThat(defaults.get(UpstreamLimit.RESPONSE)).isEqualTo(defaults.response());
        assertThat(defaults.get(UpstreamLimit.FIRST_CHUNK)).isEqualTo(defaults.firstChunk());
        assertThat(defaults.get(UpstreamLimit.STREAM_IDLE)).isEqualTo(defaults.streamIdle());
        assertThat(defaults.get(UpstreamLimit.REQUEST)).isEqualTo(defaults.request());
        assertThat(defaults.get(UpstreamLimit.BATCH_TRANSFER)).isEqualTo(defaults.batchTransfer());
    }

    @Test
    void eachLimitHasTheNameRoutingYamlAndThePropertiesUse() {
        assertThat(UpstreamLimit.CONNECT.key()).isEqualTo("connect");
        assertThat(UpstreamLimit.RESPONSE.key()).isEqualTo("response");
        assertThat(UpstreamLimit.FIRST_CHUNK.key()).isEqualTo("firstChunk");
        assertThat(UpstreamLimit.STREAM_IDLE.key()).isEqualTo("streamIdle");
        assertThat(UpstreamLimit.REQUEST.key()).isEqualTo("request");
        assertThat(UpstreamLimit.BATCH_TRANSFER.key()).isEqualTo("batchTransfer");
    }

    @Test
    void anInvalidOverrideIsRefusedWhenItIsDeclaredNotWhenItIsApplied() {
        assertThatThrownBy(() -> TimeoutOverrides.of(Map.of(UpstreamLimit.FIRST_CHUNK, Duration.ZERO)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("timeouts.firstChunk");
    }
}
