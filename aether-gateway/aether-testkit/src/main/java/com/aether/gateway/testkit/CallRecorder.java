package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.router.resilience.ContainedAttemptObserver;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The gateway's log. It joins two views of a call: the attempts the
 * router reports through {@link ProviderAttemptObserver}, and the
 * exchanges the {@link RecordingAdapter}s see. The router announces an
 * attempt and then calls the adapter on the same thread, so the attempt
 * waiting on the current thread is the one an exchange belongs to. That
 * hand-over lives in an instance-level {@link ThreadLocal}: nothing is
 * static, and gateways never see each other's calls.
 */
final class CallRecorder {

    private sealed interface Target {

        void accept(ProviderInteraction interaction);

        record OneAttempt(OpenAttempt attempt) implements Target {
            @Override
            public void accept(ProviderInteraction interaction) {
                attempt.interaction = interaction;
            }
        }

        record WholeCall(OpenCall call) implements Target {
            @Override
            public void accept(ProviderInteraction interaction) {
                call.direct.add(interaction);
            }
        }
    }

    private static final class OpenAttempt {
        private final ProviderAttempt attempt;
        private volatile AttemptOutcome outcome;
        private volatile ProviderInteraction interaction;

        private OpenAttempt(ProviderAttempt attempt) {
            this.attempt = attempt;
        }

        private Attempt closed() {
            AttemptOutcome ended = outcome == null ? AttemptOutcome.failed("unfinished") : outcome;
            Attempt.Outcome result = switch (ended.outcome()) {
                case "served" -> Attempt.Outcome.SERVED;
                case "failed_over" -> Attempt.Outcome.FAILED_OVER;
                default -> Attempt.Outcome.FAILED;
            };
            return new Attempt(attempt.number(), attempt.provider(), attempt.model(), result, ended.errorType(),
                    Optional.ofNullable(interaction), ended.retryAfter());
        }
    }

    final class OpenCall {
        private final Operation operation;
        private final String model;
        private final Instant startedAt;
        private final List<OpenAttempt> attempts = new CopyOnWriteArrayList<>();
        private final List<ProviderInteraction> direct = new CopyOnWriteArrayList<>();

        private OpenCall(Operation operation, String model) {
            this.operation = operation;
            this.model = model;
            this.startedAt = clock.instant();
        }

        ProviderAttemptObserver observing(ProviderAttemptObserver alsoNotify) {
            ProviderAttemptObserver contained = ContainedAttemptObserver.around(alsoNotify);
            return attempt -> {
                OpenAttempt open = new OpenAttempt(attempt);
                attempts.add(open);
                Target target = new Target.OneAttempt(open);
                waiting.set(target);
                ProviderAttemptObserver.InFlightAttempt downstream = contained.started(attempt);
                return new ProviderAttemptObserver.InFlightAttempt() {
                    @Override
                    public void ended(AttemptOutcome outcome) {
                        close(outcome);
                        downstream.ended(outcome);
                    }

                    @Override
                    public void endedEarlier(AttemptOutcome outcome, Duration ago) {
                        close(outcome);
                        downstream.endedEarlier(outcome, ago);
                    }

                    private void close(AttemptOutcome outcome) {
                        open.outcome = outcome;
                        if (waiting.get() == target) {
                            waiting.remove();
                        }
                    }
                };
            };
        }

        <T> T collectingDirectly(Supplier<T> routed) {
            waiting.set(new Target.WholeCall(this));
            try {
                return routed.get();
            } finally {
                waiting.remove();
            }
        }

        List<Attempt> attempts() {
            return attempts.stream().map(OpenAttempt::closed).toList();
        }

        List<ProviderInteraction> directInteractions() {
            return List.copyOf(direct);
        }

        GatewayCall finish(List<Attempt> finalAttempts, Optional<String> servedBy, Optional<String> errorCode, Usage usage,
                           Function<Attempt, Optional<BigDecimal>> costOf) {
            Optional<BigDecimal> cost = finalAttempts.stream()
                    .filter(attempt -> attempt.outcome() == Attempt.Outcome.SERVED)
                    .findFirst()
                    .flatMap(costOf);
            Duration duration = Duration.between(startedAt, clock.instant());
            synchronized (calls) {
                GatewayCall call = new GatewayCall(calls.size() + 1, operation, model, finalAttempts, servedBy, errorCode, usage, duration, cost);
                calls.add(call);
                return call;
            }
        }
    }

    private final VirtualClock clock;
    private final List<GatewayCall> calls = new ArrayList<>();
    private final List<ProviderInteraction> interactions = new CopyOnWriteArrayList<>();
    private final AtomicInteger interactionIds = new AtomicInteger();
    private final ThreadLocal<Target> waiting = new ThreadLocal<>();

    CallRecorder(VirtualClock clock) {
        this.clock = clock;
    }

    OpenCall open(Operation operation, String model) {
        return new OpenCall(operation, model);
    }

    List<GatewayCall> calls() {
        synchronized (calls) {
            return List.copyOf(calls);
        }
    }

    List<ProviderInteraction> interactions() {
        return interactions.stream().sorted(java.util.Comparator.comparingInt(ProviderInteraction::id)).toList();
    }

    /**
     * Called by an adapter as it is invoked: claims the attempt announced
     * on this thread and returns where to file the exchange once it ends,
     * which for a stream is later and on another thread.
     */
    Consumer<Function<Integer, ProviderInteraction>> exchangeStarted() {
        Target target = waiting.get();
        if (target instanceof Target.OneAttempt) {
            waiting.remove();
        }
        int id = interactionIds.incrementAndGet();
        return build -> {
            ProviderInteraction interaction = build.apply(id);
            interactions.add(interaction);
            if (target != null) {
                target.accept(interaction);
            }
        };
    }
}
