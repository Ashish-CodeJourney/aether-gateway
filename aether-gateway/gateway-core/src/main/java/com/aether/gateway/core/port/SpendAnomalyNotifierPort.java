package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.anomaly.SpendAnomaly;

/** Where detected spend spikes go (the budget-alert webhooks, plus a metric). */
public interface SpendAnomalyNotifierPort {

    SpendAnomalyNotifierPort NONE = anomaly -> {
    };

    void deliver(SpendAnomaly anomaly);
}
