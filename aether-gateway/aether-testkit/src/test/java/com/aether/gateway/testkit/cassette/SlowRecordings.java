package com.aether.gateway.testkit.cassette;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.Streaming;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/** Cassettes with recorded timings, made without waiting for them. */
public final class SlowRecordings {

    private SlowRecordings() {
    }

    /** A cassette of one stream whose chunks, one per word, came this long after each other. */
    public static CassetteStore oneStream(String name, Duration betweenChunks, String text) {
        CassetteStore store = CassetteStore.inMemory();
        AtomicLong clock = new AtomicLong();
        try (CassetteSession recording = CassetteSession.builder()
                .store(store).name(name).mode(CassetteMode.RECORD).environment(RecordingEnvironment.of(key -> null, key -> null))
                .recordTimings(() -> clock.addAndGet(betweenChunks.toNanos()))
                .open()) {
            MockLlm live = MockLlm.named("primary").alwaysReplies(Reply.text(text).streamedAs(Streaming.byWord()));
            AetherTestGateway.of(recording.provider(live)).stream("gpt-4o", "count");
        }
        return store;
    }
}
