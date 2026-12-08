package com.aether.gateway.core.domain.batch;

public record BatchCounts(int total, int completed, int failed) {

    public static final BatchCounts NONE = new BatchCounts(0, 0, 0);
}
