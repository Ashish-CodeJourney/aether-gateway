package com.aether.gateway.core.domain.pii;

import java.util.Map;

public sealed interface PiiScreening<T> permits PiiScreening.Passed, PiiScreening.Blocked {

    Map<PiiCategory, Long> detections();

    record Passed<T>(T request, PiiVault vault, Map<PiiCategory, Long> detections) implements PiiScreening<T> {
        public Passed {
            detections = Map.copyOf(detections);
        }
    }

    record Blocked<T>(Map<PiiCategory, Long> detections) implements PiiScreening<T> {
        public Blocked {
            detections = Map.copyOf(detections);
        }
    }
}
