package com.aether.gateway.live;

/** What is verified per provider, in the order it runs and the order the summary table shows it. */
enum LiveCheck {
    CHAT("chat"),
    STREAMING("streaming"),
    TOOL_CALL("tool-call"),
    ERROR("error"),
    EMBEDDINGS("embeddings"),
    USAGE("usage"),
    BATCH("batch");

    private final String label;

    LiveCheck(String label) {
        this.label = label;
    }

    String label() {
        return label;
    }
}
