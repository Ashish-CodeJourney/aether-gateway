package com.aether.gateway.proxy.web.batch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.function.IntUnaryOperator;

/**
 * Issue #26: refreshes batches nobody retrieves, so a batch that ends is
 * settled against its key's budget and billed even if its results are
 * never downloaded.
 */
@Component
public class BatchPoller {

    private static final Logger log = LoggerFactory.getLogger(BatchPoller.class);

    private final IntUnaryOperator pollUnsettled;
    private final boolean enabled;
    private final int batchSize;

    @Autowired
    public BatchPoller(BatchController controller,
                       @Value("${aether.batches.poller-enabled:true}") boolean enabled,
                       @Value("${aether.batches.poll-batch-size:100}") int batchSize) {
        this(controller::pollUnsettled, enabled, batchSize);
    }

    BatchPoller(IntUnaryOperator pollUnsettled, boolean enabled, int batchSize) {
        this.pollUnsettled = pollUnsettled;
        this.enabled = enabled;
        this.batchSize = batchSize;
    }

    @Scheduled(initialDelayString = "${aether.batches.poll-initial-delay:PT30S}", fixedDelayString = "${aether.batches.poll-interval:PT1M}")
    public void scheduledPoll() {
        poll();
    }

    int poll() {
        if (!enabled) {
            return 0;
        }
        try {
            int settled = pollUnsettled.applyAsInt(batchSize);
            if (settled > 0) {
                log.info("settled {} finished batch(es)", settled);
            }
            return settled;
        } catch (RuntimeException e) {
            log.warn("batch poll failed: {}", e.getMessage());
            return 0;
        }
    }
}
