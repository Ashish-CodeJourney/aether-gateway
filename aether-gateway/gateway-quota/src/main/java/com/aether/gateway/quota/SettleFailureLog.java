package com.aether.gateway.quota;

import java.time.Duration;
import java.util.function.Consumer;

/** Says what could not be given back. */
final class SettleFailureLog {

    SettleFailureLog(Consumer<String> lines, Duration interval) {
    }

    void failed(String what, String keyId, String requestId, RuntimeException why) {
    }
}
