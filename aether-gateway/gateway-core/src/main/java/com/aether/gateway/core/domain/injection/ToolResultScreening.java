package com.aether.gateway.core.domain.injection;

import com.aether.gateway.core.domain.ChatCompletionRequest;

import java.util.Map;

/** Outcome of screening a request's {@code role: "tool"} messages; detections count occurrences per rule. */
public sealed interface ToolResultScreening permits ToolResultScreening.Passed, ToolResultScreening.Flagged, ToolResultScreening.Stripped, ToolResultScreening.Blocked {

    Map<String, Long> detections();

    record Passed(Map<String, Long> detections) implements ToolResultScreening {
        public Passed {
            detections = Map.copyOf(detections);
        }
    }

    record Flagged(Map<String, Long> detections) implements ToolResultScreening {
        public Flagged {
            detections = Map.copyOf(detections);
        }
    }

    record Blocked(Map<String, Long> detections) implements ToolResultScreening {
        public Blocked {
            detections = Map.copyOf(detections);
        }
    }

    /** {@code request} is the request to forward: each suspicious tool result wrapped as untrusted data. */
    record Stripped(Map<String, Long> detections, ChatCompletionRequest request) implements ToolResultScreening {
        public Stripped {
            detections = Map.copyOf(detections);
        }
    }
}
