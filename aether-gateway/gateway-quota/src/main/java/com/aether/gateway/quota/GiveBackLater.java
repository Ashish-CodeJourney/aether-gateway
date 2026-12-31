package com.aether.gateway.quota;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;

/**
 * Gives back, on a thread of its own, what Redis may have taken for a
 * request although its answer never came. Tried again for a while, since
 * the Redis that did not answer may take a moment to come back; so only
 * for steps that are harmless when repeated.
 */
final class GiveBackLater {

    private static final List<Duration> PAUSES = List.of(Duration.ZERO, Duration.ofSeconds(1), Duration.ofSeconds(5),
            Duration.ofSeconds(15), Duration.ofSeconds(60));
    private static final int AT_ONCE = 10_000;

    private final Semaphore room = new Semaphore(AT_ONCE);

    void giveBack(Runnable release, Consumer<RuntimeException> onFailure) {
        if (!room.tryAcquire()) {
            onFailure.accept(new TransientDataAccessResourceException(
                    AT_ONCE + " reservations with an unknown outcome are being given back already"));
            return;
        }
        Thread.ofVirtual().name("aether-quota-give-back").start(() -> {
            try {
                attempts(release).ifPresent(onFailure);
            } finally {
                room.release();
            }
        });
    }

    private static Optional<RuntimeException> attempts(Runnable release) {
        RuntimeException last = null;
        for (Duration pause : PAUSES) {
            try {
                Thread.sleep(pause);
                release.run();
                return Optional.empty();
            } catch (DataAccessException stillUnavailable) {
                last = stillUnavailable;
            } catch (RuntimeException cannotBeMended) {
                return Optional.of(cannotBeMended);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return Optional.ofNullable(last);
    }
}
