package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.pii.PiiCategory;

import java.util.Map;
import java.util.stream.Collectors;

final class PiiBlockMessage {

    private PiiBlockMessage() {
    }

    static String of(Map<PiiCategory, Long> detections) {
        String categories = detections.keySet().stream().sorted().map(Enum::name).collect(Collectors.joining(", "));
        return "Request contains data this API key's PII policy blocks: " + categories;
    }
}
