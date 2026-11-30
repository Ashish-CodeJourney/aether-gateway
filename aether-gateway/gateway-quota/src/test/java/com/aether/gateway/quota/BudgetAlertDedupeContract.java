package com.aether.gateway.quota;

import com.aether.gateway.core.port.BudgetAlertDedupePort;
import org.junit.jupiter.api.Test;

import java.time.YearMonth;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class BudgetAlertDedupeContract {

    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11);

    protected abstract BudgetAlertDedupePort dedupe();

    private static String freshKey() {
        return "key-" + UUID.randomUUID();
    }

    @Test
    void theFirstFiringOfAnAlertIsAllowedAndRepeatsAreSuppressed() {
        var dedupe = dedupe();
        String key = freshKey();

        assertThat(dedupe.markFired(key, NOVEMBER, "usage-80")).isTrue();
        assertThat(dedupe.markFired(key, NOVEMBER, "usage-80")).isFalse();
    }

    @Test
    void eachThresholdIsTrackedSeparately() {
        var dedupe = dedupe();
        String key = freshKey();

        assertThat(dedupe.markFired(key, NOVEMBER, "usage-50")).isTrue();
        assertThat(dedupe.markFired(key, NOVEMBER, "usage-80")).isTrue();
    }

    @Test
    void eachKeyIsTrackedSeparately() {
        var dedupe = dedupe();

        assertThat(dedupe.markFired(freshKey(), NOVEMBER, "usage-50")).isTrue();
        assertThat(dedupe.markFired(freshKey(), NOVEMBER, "usage-50")).isTrue();
    }

    @Test
    void aNewMonthReArmsEveryAlert() {
        var dedupe = dedupe();
        String key = freshKey();

        dedupe.markFired(key, NOVEMBER, "usage-50");

        assertThat(dedupe.markFired(key, NOVEMBER.plusMonths(1), "usage-50")).isTrue();
    }

    @Test
    void anAlertCanBeReleasedSoAFailedDeliveryIsRetriedOnTheNextPass() {
        var dedupe = dedupe();
        String key = freshKey();
        dedupe.markFired(key, NOVEMBER, "usage-50");

        dedupe.release(key, NOVEMBER, "usage-50");

        assertThat(dedupe.markFired(key, NOVEMBER, "usage-50")).isTrue();
    }
}
