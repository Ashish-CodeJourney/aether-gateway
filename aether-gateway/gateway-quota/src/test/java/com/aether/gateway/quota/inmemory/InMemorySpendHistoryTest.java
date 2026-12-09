package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.domain.anomaly.InMemorySpendHistory;
import com.aether.gateway.core.port.SpendHistoryPort;
import com.aether.gateway.quota.SpendHistoryContract;

class InMemorySpendHistoryTest extends SpendHistoryContract {

    private SpendHistoryPort last;

    @Override
    protected SpendHistoryPort history(long fineRetention, long coarseRetention) {
        last = new InMemorySpendHistory(fineRetention, coarseRetention);
        return last;
    }

    @Override
    protected SpendHistoryPort sharedPeer(long retentionBuckets) {
        return last;
    }
}
