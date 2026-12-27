package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The limits for the whole gateway are written in properties, and a
 * property accepts exactly what a {@code timeouts:} block in
 * routing.yaml accepts: a number with a unit, or an ISO-8601 duration.
 * A number without a unit is refused in both places, so the same value
 * never means one thing in one file and another thing in the other.
 */
class GlobalTimeoutsTest {

    @Test
    void aPropertyIsReadTheWayRoutingYamlReadsADuration() {
        UpstreamTimeouts limits = GlobalTimeouts.of("2s", "45s", "1.5s", "PT15S", "90s", "45m");

        assertThat(limits).isEqualTo(new UpstreamTimeouts(Duration.ofSeconds(2), Duration.ofSeconds(45), Duration.ofMillis(1500),
                Duration.ofSeconds(15), Duration.ofSeconds(90), Duration.ofMinutes(45)));
    }

    @Test
    void aPropertyThatIsNotSetOrIsBlankKeepsItsDefault() {
        assertThat(GlobalTimeouts.of(null, null, " ", "", null, null)).isEqualTo(UpstreamTimeouts.DEFAULTS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"30", "30000", "soon", "5d", "1e3s"})
    void aValueWithoutAUnitOrThatIsNoDurationIsRefusedNamingTheProperty(String written) {
        assertThatThrownBy(() -> GlobalTimeouts.of(null, written, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing.timeouts.response")
                .hasMessageContaining("'" + written + "'")
                .hasMessageContaining("unit")
                .hasMessageContaining("30s");
    }

    @ParameterizedTest
    @CsvSource({"0s", "-5s", "2h", "PT0S", "99999999999999999999h"})
    void aLimitOfZeroBelowZeroOrOverAnHourIsRefusedNamingTheProperty(String written) {
        assertThatThrownBy(() -> GlobalTimeouts.of(null, null, written, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing.timeouts.first-chunk")
                .hasMessageContaining("longer than zero and at most 1h");
    }

    @Test
    void theLimitOfABatchTransferHasAPropertyOfItsOwn() {
        assertThat(GlobalTimeouts.propertyOf(UpstreamLimit.BATCH_TRANSFER)).isEqualTo("aether.routing.timeouts.batch-transfer");
        assertThatThrownBy(() -> GlobalTimeouts.of(null, null, null, null, null, "soon"))
                .hasMessageContaining("aether.routing.timeouts.batch-transfer");
    }
}
