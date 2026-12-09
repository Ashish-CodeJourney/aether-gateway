package com.aether.gateway.proxy.web.batch;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class BatchPollerTest {

    @Test
    void eachPassSettlesUpToTheConfiguredNumberOfBatches() {
        List<Integer> limits = new CopyOnWriteArrayList<>();
        var poller = new BatchPoller(limit -> {
            limits.add(limit);
            return 3;
        }, true, 50);

        assertThat(poller.poll()).isEqualTo(3);
        assertThat(limits).containsExactly(50);
    }

    @Test
    void aDisabledPollerLeavesBatchesAlone() {
        List<Integer> limits = new CopyOnWriteArrayList<>();
        var poller = new BatchPoller(limit -> {
            limits.add(limit);
            return 1;
        }, false, 50);

        assertThat(poller.poll()).isZero();
        assertThat(limits).isEmpty();
    }

    @Test
    void aFailedPassIsSwallowedSoTheNextOneStillRuns() {
        var poller = new BatchPoller(limit -> {
            throw new IllegalStateException("store down");
        }, true, 50);

        assertThat(poller.poll()).isZero();
    }
}
