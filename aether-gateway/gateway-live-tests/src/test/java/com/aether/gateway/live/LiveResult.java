package com.aether.gateway.live;

/** The outcome of one check against one provider. {@code detail} is empty for a pass, and is always one scrubbed line. */
record LiveResult(String provider, LiveCheck check, Status status, String detail) {

    private static final int MAX_DETAIL_LENGTH = 500;

    enum Status {
        PASS("pass"),
        FAIL("fail"),
        SKIPPED("skipped");

        private final String label;

        Status(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    LiveResult {
        String oneLine = detail == null ? "" : detail.replaceAll("\\s+", " ").strip();
        detail = oneLine.length() > MAX_DETAIL_LENGTH ? oneLine.substring(0, MAX_DETAIL_LENGTH) + "..." : oneLine;
    }

    String tsvLine() {
        return String.join("\t", provider, check.label(), status.label(), detail);
    }
}
