package com.aether.gateway.proxy.web;

import com.aether.gateway.core.port.MetricsPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Counts the requests whose serving model has no usable price, and warns once for each such model. */
final class UnpricedModels {

    /** On a response: its cost of 0 means unknown, not free. */
    static final String HEADER = "X-Aether-Cost-Unpriced";

    private static final Logger log = LoggerFactory.getLogger(UnpricedModels.class);

    private final MetricsPort metrics;
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    UnpricedModels(MetricsPort metrics) {
        this.metrics = metrics;
    }

    void served(String provider, String model) {
        metrics.unpricedRequest(provider, model);
        if (warned.add(provider + "|" + model)) {
            log.warn("No usable price for provider '{}' model '{}' in the cost model; its requests are recorded at $0. "
                    + "Add or complete its entry in cost-model.yaml and POST /admin/cost-model/reload.", provider, model);
        }
    }
}
