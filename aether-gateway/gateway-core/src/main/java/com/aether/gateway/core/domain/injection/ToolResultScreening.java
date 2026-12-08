package com.aether.gateway.core.domain.injection;

import java.util.Map;

/** Outcome of screening a request's {@code role: "tool"} messages; detections count occurrences per rule. */
public sealed interface ToolResultScreening permits ToolResultScreening.Passed, ToolResultScreening.Flagged, ToolResultScreening.Blocked {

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
}
