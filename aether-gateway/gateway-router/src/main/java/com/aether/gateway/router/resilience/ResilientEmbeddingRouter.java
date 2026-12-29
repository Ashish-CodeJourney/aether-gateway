package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.EndedBy;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.RouteResolver;
import com.aether.gateway.core.domain.TimeoutBudget;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * The embeddings counterpart of {@link ResilientRouter}: same route
 * resolution, same (provider, model)-keyed breakers and per-provider
 * bulkheads (shared registries, so a provider's health is one fact across
 * both endpoints), same full-jitter retries and request-wide timeout
 * budget. Kept as a sibling rather than generalising ResilientRouter so
 * the chat path stays untouched while it is being extended in parallel.
 *
 * <p>Two embeddings-specific rules: a chain member whose provider has no
 * embeddings API is skipped (not counted against its breaker), and if no
 * member supports embeddings at all the caller gets a 400 naming the
 * route, since retrying can never help. {@code attemptCount} counts every
 * provider call made across the whole chain.
 *
 * <p>Every call is bounded by the {@code response} limit and
 * by what is left of the request's budget, exactly as a chat call that
 * is not streamed is in {@link ResilientRouter}.
 */
public class ResilientEmbeddingRouter implements EmbeddingUseCase {

    private final RoutingSource routingSource;
    private final CircuitBreakerRegistry breakerRegistry;
    private final BulkheadRegistry bulkheadRegistry;
    private final Retries retries;
    private final RequestLimits limits;
    private final BreakerHintGateway breakerHintGateway;
    private final UpstreamCalls calls;
    private final LongSupplier nanoClock;
    private final LeftAlone leftAlone;
    private final OpenCircuits openCircuits;
    private final Consumer<String> onPassedOver;
    private final RouteResolver routeResolver = new RouteResolver();
    private final Random random = new Random();

    /** The global limits, which a provider or a route may replace for itself; every call is cut when its limit passes. */
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryBackoff retryBackoff,
            int maxRetriesPerProvider,
            UpstreamTimeouts limits,
            BreakerHintGateway breakerHintGateway) {
        this(routingSource, breakerRegistry, bulkheadRegistry, new RetryRules(retryBackoff, maxRetriesPerProvider), limits, limits.request(),
                breakerHintGateway, UpstreamCalls.cutOnTime());
    }

    /**
     * As the constructor above, with every rule for asking a provider
     * again: how often, after what backoff, and how long a wait of the
     * provider's own choosing ({@code Retry-After}) is honoured. The
     * constructors that take a backoff honour waits of up to
     * {@link RetryRules#DEFAULT_MAX_RETRY_AFTER_WAIT}.
     */
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryRules rules,
            UpstreamTimeouts limits,
            BreakerHintGateway breakerHintGateway) {
        this(routingSource, breakerRegistry, bulkheadRegistry, rules, limits, limits.request(), breakerHintGateway, UpstreamCalls.cutOnTime());
    }

    /**
     * As the constructor above, telling {@code onPassedOver} the name of
     * a provider each time a request is taken to another one because that
     * provider had asked an earlier request to come back later.
     */
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryRules rules,
            UpstreamTimeouts limits,
            BreakerHintGateway breakerHintGateway,
            Consumer<String> onPassedOver) {
        this(routingSource, breakerRegistry, bulkheadRegistry, rules, limits, limits.request(), breakerHintGateway, UpstreamCalls.cutOnTime(),
                onPassedOver);
    }

    /**
     * On simulated time, for tests, with the default limits and
     * {@code requestBudget}, which may be of any length, as the time a
     * whole request has. As with a plain clock, <b>calls are
     * not cut</b>: each runs on the caller's thread and is judged by
     * {@code time} when it returns. A wait before a retry moves
     * {@code time} on instead of sleeping.
     */
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryRules rules,
            Duration requestBudget,
            BreakerHintGateway breakerHintGateway,
            SimulatedTime time) {
        this(routingSource, breakerRegistry, bulkheadRegistry, rules, UpstreamTimeouts.DEFAULTS, requestBudget, breakerHintGateway,
                UpstreamCalls.simulatedOn(time));
    }

    /** On simulated time, with every limit an application sets and not only the request's. */
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryRules rules,
            UpstreamTimeouts limits,
            BreakerHintGateway breakerHintGateway,
            SimulatedTime time) {
        this(routingSource, breakerRegistry, bulkheadRegistry, rules, limits, limits.request(), breakerHintGateway,
                UpstreamCalls.simulatedOn(time));
    }

    /** As the constructor for a request budget on simulated time, with the listener for providers passed over. */
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryRules rules,
            Duration requestBudget,
            BreakerHintGateway breakerHintGateway,
            SimulatedTime time,
            Consumer<String> onPassedOver) {
        this(routingSource, breakerRegistry, bulkheadRegistry, rules, UpstreamTimeouts.DEFAULTS, requestBudget, breakerHintGateway,
                UpstreamCalls.simulatedOn(time), onPassedOver);
    }

    /**
     * The global limits, judged on {@code nanoClock}.
     *
     * <p><b>This constructor does not cut calls.</b> It is for a clock
     * that is not the wall clock, such as a test's virtual one, on which
     * nothing can wait. Time is read from {@code nanoClock}; every call
     * to a provider runs on the caller's thread and is never
     * interrupted; when it returns, a call that took longer than its
     * limit on that clock is counted as a {@code provider_timeout} and
     * its answer is thrown away. A provider that really hangs therefore
     * hangs the caller. To have calls cut, use the constructor without a
     * clock, also when the clock would be {@code System::nanoTime}.
     */
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryBackoff retryBackoff,
            int maxRetriesPerProvider,
            UpstreamTimeouts limits,
            BreakerHintGateway breakerHintGateway,
            LongSupplier nanoClock) {
        this(routingSource, breakerRegistry, bulkheadRegistry, new RetryRules(retryBackoff, maxRetriesPerProvider), limits, limits.request(),
                breakerHintGateway, UpstreamCalls.judgedOn(nanoClock));
    }

    /**
     * The default limits with {@code totalTimeoutBudget} as the time a
     * whole request has. Every call is cut when its limit passes, which
     * calls made through this constructor were not before 1.7.
     */
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryBackoff retryBackoff,
            int maxRetriesPerProvider,
            Duration totalTimeoutBudget,
            BreakerHintGateway breakerHintGateway) {
        this(routingSource, breakerRegistry, bulkheadRegistry, new RetryRules(retryBackoff, maxRetriesPerProvider), UpstreamTimeouts.DEFAULTS,
                totalTimeoutBudget, breakerHintGateway, UpstreamCalls.cutOnTime());
    }

    /**
     * The default limits with {@code totalTimeoutBudget} as the time a
     * whole request has, judged on {@code nanoClock}.
     *
     * <p><b>This constructor does not cut calls.</b> It is for a clock
     * that is not the wall clock, such as a test's virtual one, on which
     * nothing can wait. Time is read from {@code nanoClock}; every call
     * to a provider runs on the caller's thread and is never
     * interrupted; when it returns, a call that took longer than its
     * limit on that clock is counted as a {@code provider_timeout} and
     * its answer is thrown away. A provider that really hangs therefore
     * hangs the caller. To have calls cut, use the constructor without a
     * clock, also when the clock would be {@code System::nanoTime}.
     *
     * <p>Before 1.7 this constructor only chose the clock the request's
     * time was read from, and no call had a limit. Since 1.7 the default
     * limits are judged as described, and a request that runs out of
     * time ends as {@code 504 provider_timeout}.
     *
     * @deprecated pass the limits themselves: use the constructor that
     *     takes an {@link UpstreamTimeouts} and a clock, which does the
     *     same with limits of your choosing.
     */
    @Deprecated(since = "1.7")
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryBackoff retryBackoff,
            int maxRetriesPerProvider,
            Duration totalTimeoutBudget,
            BreakerHintGateway breakerHintGateway,
            LongSupplier nanoClock) {
        this(routingSource, breakerRegistry, bulkheadRegistry, new RetryRules(retryBackoff, maxRetriesPerProvider), UpstreamTimeouts.DEFAULTS,
                totalTimeoutBudget, breakerHintGateway, UpstreamCalls.judgedOn(nanoClock));
    }

    private ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryRules rules,
            UpstreamTimeouts limits,
            Duration requestBudget,
            BreakerHintGateway breakerHintGateway,
            UpstreamCalls calls) {
        this(routingSource, breakerRegistry, bulkheadRegistry, rules, limits, requestBudget, breakerHintGateway, calls, passedOver -> { });
    }

    private ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryRules rules,
            UpstreamTimeouts limits,
            Duration requestBudget,
            BreakerHintGateway breakerHintGateway,
            UpstreamCalls calls,
            Consumer<String> onPassedOver) {
        this.routingSource = routingSource;
        this.breakerRegistry = breakerRegistry;
        this.bulkheadRegistry = bulkheadRegistry;
        this.retries = new Retries(rules, random, !calls.isSimulated());
        this.limits = new RequestLimits(limits, requestBudget, routingSource);
        this.breakerHintGateway = breakerHintGateway;
        this.calls = calls;
        this.nanoClock = calls.nanoClock();
        this.leftAlone = new LeftAlone(nanoClock, rules.maxRetryAfterWait());
        this.openCircuits = new OpenCircuits(breakerRegistry);
        this.onPassedOver = onPassedOver;
    }

    private static final class Attempts {
        private final WaitsAskedFor waits;
        private final ChainWalk walk;
        private final LeftAlone.ForOneRequest leaveAlone;
        private final ProviderAttemptObserver observer;
        private int announced;
        private final AtomicInteger calls = new AtomicInteger();
        private boolean anySupported;
        private ProviderResponse.ProviderError lastCallTimedOut;
        private EmbeddingOutcome.Failure lastHadNoCredentials;
        private ChainMember hadNoCredentials;

        private Attempts(WaitsAskedFor waits, ChainWalk walk, LeftAlone.ForOneRequest leaveAlone, ProviderAttemptObserver observer) {
            this.waits = waits;
            this.walk = walk;
            this.leaveAlone = leaveAlone;
            this.observer = observer;
        }

        private ProviderAttemptObserver.InFlightAttempt start(ChainMember member) {
            return observer.started(new ProviderAttempt(member.provider(), member.model(), ++announced));
        }

        private void called(ChainMember member) {
            calls.incrementAndGet();
            walk.called(member);
        }

        private AttemptOutcome movedOn(String errorType, TimeoutBudget budget) {
            return walk.isAtItsEnd() || budget.isExhausted() ? AttemptOutcome.failed(errorType) : AttemptOutcome.failedOver(errorType);
        }

        /** Whether others are tried before this provider, because it asked an earlier request to come back later than now. */
        private boolean leavesForLast(ChainWalk.Step step) {
            Optional<Duration> timeLeft = step.isFirstTry() ? leaveAlone.timeLeft(step.member()) : Optional.empty();
            timeLeft.ifPresent(left -> waits.leftAlone(step.member(), left));
            // It was called before and answered as a provider with an embeddings API.
            anySupported = anySupported || timeLeft.isPresent();
            if (timeLeft.isEmpty() || walk.isAtItsEnd()) {
                return false;
            }
            start(step.member()).ended(AttemptOutcome.failedOver(AttemptOutcome.WAITING_RETRY_AFTER).withRetryAfter(timeLeft));
            walk.leaveForLast(step.member());
            return true;
        }
    }

    private static boolean isUnsupported(EmbeddingOutcome outcome) {
        return outcome instanceof EmbeddingOutcome.Failure failure && failure.isUnsupported();
    }

    private static boolean hasNoCredentials(EmbeddingOutcome outcome) {
        return outcome instanceof EmbeddingOutcome.Failure failure && FailureClassifier.isMissingCredentials(failure.error());
    }

    /**
     * Forgets what earlier calls taught this router about the providers,
     * so that the next one starts with each in its place: every circuit
     * breaker of the registry is closed with nothing counted, and no
     * provider is left alone for a wait it asked for. Meant for tests that
     * share a router.
     *
     * <p>Bulkheads are left as they are: they hold no history, only the
     * calls in flight, and each gives its slot back when it ends. A call
     * still in flight can also teach the router something new when it
     * fails after this.
     */
    public void forgetFailures() {
        breakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        leftAlone.forget();
    }

    /** {@link #forgetFailures()} for one provider, with every model it is called with. */
    public void forgetFailures(String provider) {
        breakerRegistry.getAllCircuitBreakers().stream()
                .filter(breaker -> breaker.getName().startsWith(provider + ":"))
                .forEach(CircuitBreaker::reset);
        leftAlone.forget(provider);
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        return embed(request, ProviderAttemptObserver.NOOP);
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request, ProviderAttemptObserver observer) {
        Optional<RouteConfig> route = routingSource.routeFor(request.model());
        if (route.isEmpty()) {
            return failure("unknown_route", "No route configured for model " + request.model(), 400, List.of(), 0, Optional.empty());
        }

        TimeoutBudget budget = new TimeoutBudget(limits.requestBudgetOf(route.get()));
        List<ChainMember> order = routeResolver.resolveAttemptOrder(route.get(), random);
        ChainWalk walk = new ChainWalk(order, nanoClock, onPassedOver);
        Attempts attempts = new Attempts(new WaitsAskedFor(nanoClock), walk, leftAlone.forRequest(order, routingSource, request.apiKeyId()),
                ContainedAttemptObserver.around(observer));
        while (!budget.isExhausted()) {
            ChainWalk.Step step = walk.next().orElse(null);
            if (step == null) {
                break;
            }
            ChainMember member = step.member();
            Optional<ProviderAdapter> adapter = routingSource.adapterFor(member.provider());
            if (adapter.isEmpty()) {
                continue;
            }
            attempts.lastHadNoCredentials = null;
            if (attempts.leavesForLast(step)) {
                continue;
            }
            Optional<Duration> wait = waitFor(step, budget);
            if (wait.isEmpty()) {
                continue;
            }
            if (step.failures() > 0) {
                try {
                    calls.waitBeforeARetry(wait.get());
                } catch (UpstreamCalls.Cancelled e) {
                    return cancelledWhileCalling(member, attempts);
                }
            }
            walk.trying(member);
            Optional<EmbeddingOutcome> outcome = attemptMember(request.withModel(member.model()), route.get(), step, adapter.get(), budget, attempts);
            if (outcome.isPresent()) {
                return outcome.get();
            }
        }

        if (attempts.lastHadNoCredentials != null) {
            ProviderResponse.ProviderError error = attempts.lastHadNoCredentials.error();
            return failure(error.errorCode(), error.message(), error.httpStatus(), walk.providersTried(), attempts.calls.get(),
                    Optional.ofNullable(attempts.hadNoCredentials).map(EndedBy::of));
        }
        if (!attempts.anySupported && !walk.providersTried().isEmpty()) {
            return failure(EmbeddingOutcome.EMBEDDINGS_NOT_SUPPORTED,
                    "Route " + request.model() + " has no provider that supports embeddings (attempted: " + walk.providersTried() + ")",
                    400, walk.providersTried(), attempts.calls.get(), Optional.empty());
        }
        return new EmbeddingOutcome.Failure(limits.chainExhausted(request.model(), walk, attempts.calls.get(), attempts.calls.get(),
                route.get(), budget,
                Optional.ofNullable(attempts.lastCallTimedOut), attempts.waits.shortest()));
    }

    /** Empty means "this member is exhausted or cannot serve embeddings; move on to the next one". */
    private Optional<EmbeddingOutcome> attemptMember(
            EmbeddingRequest downstreamRequest, RouteConfig route, ChainWalk.Step step, ProviderAdapter adapter,
            TimeoutBudget budget, Attempts attempts) {
        ChainMember member = step.member();
        Duration responseLimit = limits.of(route, member).response();
        CircuitBreaker breaker = breakerFor(member);
        Bulkhead bulkhead = bulkheadRegistry.bulkhead(member.provider());
        int failures = step.failures();
        while (!budget.isExhausted()) {
            long start = nanoClock.getAsLong();
            ProviderAttemptObserver.InFlightAttempt inFlight = attempts.start(member);
            AttemptLimit limit = AttemptLimit.of(UpstreamLimit.RESPONSE, responseLimit, budget, limits.requestBudgetOf(route));
            EmbeddingOutcome outcome;
            boolean cutAtItsLimit = false;
            try {
                // A failure another provider may not have is reported to
                // the breaker by the call itself, as in ResilientRouter. A
                // provider with no credentials was never called: it is not
                // counted, and its breaker is left as it was.
                outcome = calls.call(() -> adapter.embed(downstreamRequest), bulkhead, breaker, limit.duration(),
                        ResilientEmbeddingRouter::blamedOnTheProvider, ResilientEmbeddingRouter::saysNothingAboutTheProvidersHealth);
                if (!hasNoCredentials(outcome)) {
                    attempts.calls.incrementAndGet();
                }
                if (!hasNoCredentials(outcome) && !isUnsupported(outcome)) {
                    attempts.walk.called(member);
                }
            } catch (UpstreamCalls.TimedOut e) {
                attempts.called(member);
                outcome = new EmbeddingOutcome.Failure(limit.timedOut(member.provider()));
                cutAtItsLimit = true;
            } catch (UpstreamCalls.Cancelled e) {
                if (e.whileCallingTheProvider()) {
                    attempts.called(member);
                }
                inFlight.ended(AttemptOutcome.failed("cancelled"));
                return Optional.of(cancelledWhileCalling(member, attempts));
            } catch (CallNotPermittedException e) {
                inFlight.ended(attempts.movedOn("circuit_open", budget));
                budget.spend(elapsedSince(start));
                publishIfOpen(breaker, member);
                return Optional.empty();
            } catch (BulkheadFullException e) {
                inFlight.ended(attempts.movedOn("bulkhead_full", budget));
                budget.spend(elapsedSince(start));
                return Optional.empty();
            } catch (RuntimeException e) {
                inFlight.ended(AttemptOutcome.failed(e.getClass().getSimpleName()));
                throw e;
            }
            budget.spend(cutAtItsLimit ? limit.duration() : elapsedSince(start));

            if (isUnsupported(outcome)) {
                inFlight.ended(attempts.movedOn(EmbeddingOutcome.EMBEDDINGS_NOT_SUPPORTED, budget));
                return Optional.empty();
            }
            attempts.anySupported = true;
            if (hasNoCredentials(outcome)) {
                // nothing was called, so nothing to retry
                inFlight.ended(attempts.movedOn(UpstreamFailure.CREDENTIALS_MISSING, budget));
                attempts.lastHadNoCredentials = (EmbeddingOutcome.Failure) outcome;
                attempts.hadNoCredentials = member;
                return Optional.empty();
            }
            if (outcome instanceof EmbeddingOutcome.Failure failure && FailureClassifier.failsOver(failure.error())) {
                attempts.lastCallTimedOut = RequestLimits.timeoutIn(failure.error()).orElse(null);
                attempts.waits.failed(member, failure.error());
                attempts.leaveAlone.askedToWait(member, failure.error().retryAfter());
                failures++;
                Optional<Duration> wait = attempts.walk.waitBeforeAnotherTry(retries, member, failures,
                        FailureClassifier.retriesOnTheSameProvider(failure.error()), failure.error().retryAfter(), budget,
                        new Door(breaker, openCircuits, bulkhead));
                inFlight.ended((wait.isEmpty()
                        ? attempts.movedOn(failure.error().errorCode(), budget)
                        : AttemptOutcome.failedOver(failure.error().errorCode())).withRetryAfter(failure.error().retryAfter()));
                if (wait.isEmpty()) {
                    publishIfOpen(breaker, member);
                    return Optional.empty();
                }
                try {
                    calls.waitBeforeARetry(wait.get());
                } catch (UpstreamCalls.Cancelled e) {
                    return Optional.of(cancelledWhileCalling(member, attempts));
                }
                continue;
            }
            inFlight.ended(outcome instanceof EmbeddingOutcome.Failure failure
                    ? AttemptOutcome.failed(failure.error().errorCode())
                    : AttemptOutcome.served());
            return Optional.of(attribute(outcome, member, attempts));
        }
        return Optional.empty();
    }

    /** What a caller that has stopped waiting would be told; it ends the walk without another provider being tried. */
    private static EmbeddingOutcome.Failure cancelledWhileCalling(ChainMember member, Attempts attempts) {
        return failure("request_cancelled", "The request was cancelled while waiting for provider " + member.provider(),
                499, attempts.walk.providersTried(), attempts.calls.get(), Optional.of(EndedBy.of(member)));
    }

    private static boolean saysNothingAboutTheProvidersHealth(EmbeddingOutcome outcome) {
        return outcome instanceof EmbeddingOutcome.Failure failure && FailureClassifier.saysNothingAboutTheProvidersHealth(failure.error());
    }

    private static Optional<Throwable> blamedOnTheProvider(EmbeddingOutcome outcome) {
        return outcome instanceof EmbeddingOutcome.Failure failure && FailureClassifier.failsOver(failure.error())
                ? Optional.of(new ProviderCallFailedException(failure.error()))
                : Optional.empty();
    }

    private EmbeddingOutcome attribute(EmbeddingOutcome outcome, ChainMember member, Attempts attempts) {
        List<String> chain = attempts.walk.providersTried();
        return switch (outcome) {
            case EmbeddingOutcome.Success success ->
                    new EmbeddingOutcome.Success(success.response(), member.provider(), member.model(), attempts.calls.get(), chain);
            case EmbeddingOutcome.Failure failure -> {
                ProviderResponse.ProviderError error = failure.error();
                yield failure(error.errorCode(), error.message(), error.httpStatus(), chain, attempts.calls.get(), Optional.of(EndedBy.of(member)));
            }
        };
    }

    private CircuitBreaker breakerFor(ChainMember member) {
        CircuitBreaker breaker = breakerRegistry.circuitBreaker(member.provider() + ":" + member.model());
        // ADR-004, as in ResilientRouter: a cross-replica hint may only
        // fast-open a breaker that has no local history of its own yet.
        boolean hasLocalHistory = breaker.getMetrics().getNumberOfSuccessfulCalls()
                + breaker.getMetrics().getNumberOfFailedCalls() > 0;
        if (!hasLocalHistory
                && breaker.getState() == CircuitBreaker.State.CLOSED
                && breakerHintGateway != null
                && breakerHintGateway.isHintedOpen(member.provider(), member.model())) {
            breaker.transitionToOpenState();
        }
        return breaker;
    }

    private void publishIfOpen(CircuitBreaker breaker, ChainMember member) {
        if (breakerHintGateway != null && breaker.getState() == CircuitBreaker.State.OPEN) {
            breakerHintGateway.publishOpen(member.provider(), member.model());
        }
    }

    private static EmbeddingOutcome.Failure failure(String code, String message, int status, List<String> chain, int calls,
                                                    Optional<EndedBy> endedBy) {
        return new EmbeddingOutcome.Failure(new ProviderResponse.ProviderError(code, message, status, false, calls, chain, calls).withEndedBy(endedBy));
    }

    /** The wait before this step, taken from the request's time; empty when it is not to be made and the walk goes on without the step. */
    private Optional<Duration> waitFor(ChainWalk.Step step, TimeoutBudget budget) {
        ChainMember member = step.member();
        return Optional.of(step.waitFrom(nanoClock.getAsLong()))
                .filter(new Door(breakerFor(member), openCircuits, bulkheadRegistry.bulkhead(member.provider()))::isOpenAfter)
                .flatMap(wait -> Retries.spend(wait, budget));
    }

    private Duration elapsedSince(long startNanos) {
        return Duration.ofNanos(nanoClock.getAsLong() - startNanos);
    }
}
