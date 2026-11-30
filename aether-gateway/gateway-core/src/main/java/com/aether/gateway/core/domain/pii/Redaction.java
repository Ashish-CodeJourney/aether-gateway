package com.aether.gateway.core.domain.pii;

import java.util.List;
import java.util.Map;

public record Redaction(List<String> texts, PiiVault vault, Map<PiiCategory, Long> detections) {

    public Redaction {
        texts = List.copyOf(texts);
        detections = Map.copyOf(detections);
    }

    public boolean found() {
        return !detections.isEmpty();
    }
}
