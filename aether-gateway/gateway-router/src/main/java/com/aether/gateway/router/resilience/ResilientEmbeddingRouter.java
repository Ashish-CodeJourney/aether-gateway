package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.RouteResolver;
import com.aether.gateway.core.domain.TimeoutBudget;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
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
        this.routingSource = routingSource;
        this.breakerRegistry = breakerRegistry;
        this.bulkheadRegistry = bulkheadRegistry;
        this.retries = new Retries(rules, random);
        this.limits = new RequestLimits(limits, requestBudget, routingSource);
        this.breakerHintGateway = breakerHintGateway;
        this.calls = calls;
        this.nanoClock = calls.nanoClock();
        this.leftAlone = new LeftAlone(nanoClock, rules.maxRetryAfterWait());
    }

    private static final class Attempts {
        private final WaitsAskedFor waits;
        private final List<String> providers = new ArrayList<>();
        private final AtomicInteger calls = new AtomicInteger();
        private boolean anySupported;
        private ProviderResponse.ProviderError lastCallTimedOut;
        private EmbeddingOutcome.Failure lastHadNoCredentials;

        private Attempts(WaitsAskedFor waits) {
            this.waits = waits;
        }
    }

    private static boolean hasNoCredentials(EmbeddingOutcome outcome) {
        return outcome instanceof EmbeddingOutcome.Failure failure && FailureClassifier.isMissingCredentials(failure.error());
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        Optional<RouteConfig> route = routingSource.routeFor(request.model());
        if (route.isEmpty()) {
            return failure("unknown_route", "No route configured for model " + request.model(), 400, List.of(), 0);
        }

        TimeoutBudget budget = new TimeoutBudget(limits.requestBudgetOf(route.get()));
        Attempts attempts = new Attempts(new WaitsAskedFor(nanoClock));
        for (ChainMember member : routeResolver.resolveAttemptOrder(route.get(), random)) {
            if (budget.isExhausted()) {
                break;
            }
            Optional<ProviderAdapter> adapter = routingSource.adapterFor(member.provider());
            if (adapter.isEmpty()) {
                continue;
            }
            attempts.providers.add(member.provider());
            attempts.lastHadNoCredentials = null;
            Optional<Duration> timeLeft = leftAlone.timeLeft(member, adapter.get(), request.apiKeyId());
            if (timeLeft.isPresent()) {
                // It was called before and answered as a provider with an embeddings API.
                attempts.anySupported = true;
                attempts.waits.leftAlone(member, timeLeft.get());
                continue;
            }
            Optional<EmbeddingOutcome> outcome = attemptMember(request.withModel(member.model()), route.get(), member, adapter.get(), budget, attempts);
            if (outcome.isPresent()) {
                return outcome.get();
            }
        }

        if (attempts.lastHadNoCredentials != null) {
            ProviderResponse.ProviderError error = attempts.lastHadNoCredentials.error();
            return failure(error.errorCode(), error.message(), error.httpStatus(), attempts.providers, attempts.calls.get());
        }
        if (!attempts.anySupported && !attempts.providers.isEmpty()) {
            return failure(EmbeddingOutcome.EMBEDDINGS_NOT_SUPPORTED,
                    "Route " + request.model() + " has no provider that supports embeddings (attempted: " + attempts.providers + ")",
                    400, attempts.providers, attempts.calls.get());
        }
        return new EmbeddingOutcome.Failure(limits.chainExhausted(request.model(), attempts.providers, attempts.calls.get(), attempts.calls.get(),
                route.get(), budget,
                Optional.ofNullable(attempts.lastCallTimedOut), attempts.waits.shortest()));
    }

    /** Empty means "this member is exhausted or cannot serve embeddings; move on to the next one". */
    private Optional<EmbeddingOutcome> attemptMember(
            EmbeddingRequest downstreamRequest, RouteConfig route, ChainMember member, ProviderAdapter adapter,
            TimeoutBudget budget, Attempts attempts) {
        Duration responseLimit = limits.of(route, member).response();
        CircuitBreaker breaker = breakerFor(member);
        Bulkhead bulkhead = bulkheadRegistry.bulkhead(member.provider());
        int failures = 0;
        while (!budget.isExhausted()) {
            long start = nanoClock.getAsLong();
            AttemptLimit limit = AttemptLimit.of(UpstreamLimit.RESPONSE, responseLimit, budget, limits.requestBudgetOf(route));
            EmbeddingOutcome outcome;
            boolean cutAtItsLimit = false;
            try {
                // A failure another provider may not have is reported to
                // the breaker by the call itself, as in ResilientRouter. A
                // provider with no credentials was never called: it is not
                // counted, and its breaker is left as it was.
                outcome = calls.call(() -> adapter.embed(downstreamRequest), bulkhead, breaker, limit.duration(),
                        ResilientEmbeddingRouter::blamedOnTheProvider, ResilientEmbeddingRouter::hasNoCredentials);
                if (!hasNoCredentials(outcome)) {
                    attempts.calls.incrementAndGet();
                }
            } catch (UpstreamCalls.TimedOut e) {
                attempts.calls.incrementAndGet();
                outcome = new EmbeddingOutcome.Failure(limit.timedOut(member.provider()));
                cutAtItsLimit = true;
            } catch (UpstreamCalls.Cancelled e) {
                if (e.whileCallingTheProvider()) {
                    attempts.calls.incrementAndGet();
                }
                return Optional.of(cancelledWhileCalling(member, attempts));
            } catch (CallNotPermittedException e) {
                budget.spend(elapsedSince(start));
                publishIfOpen(breaker, member);
                return Optional.empty();
            } catch (BulkheadFullException e) {
                budget.spend(elapsedSince(start));
                return Optional.empty();
            }
            budget.spend(cutAtItsLimit ? limit.duration() : elapsedSince(start));

            if (outcome instanceof EmbeddingOutcome.Failure failure && failure.isUnsupported()) {
                return Optional.empty();
            }
            attempts.anySupported = true;
            if (hasNoCredentials(outcome)) {
                // nothing was called, so nothing to retry
                attempts.lastHadNoCredentials = (EmbeddingOutcome.Failure) outcome;
                return Optional.empty();
            }
            if (outcome instanceof EmbeddingOutcome.Failure failure && FailureClassifier.failsOver(failure.error())) {
                attempts.lastCallTimedOut = RequestLimits.timeoutIn(failure.error()).orElse(null);
                attempts.waits.failed(member, failure.error());
                leftAlone.askedToWait(member, adapter, downstreamRequest.apiKeyId(), failure.error().retryAfter());
                failures++;
                Optional<Duration> wait = retries.waitBeforeAnotherTry(
                        failures, FailureClassifier.retriesOnTheSameProvider(failure.error()), failure.error().retryAfter(), budget);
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
            return Optional.of(attribute(outcome, member, attempts));
        }
        return Optional.empty();
    }

    /** What a caller that has stopped waiting would be told; it ends the walk without another provider being tried. */
    private static EmbeddingOutcome.Failure cancelledWhileCalling(ChainMember member, Attempts attempts) {
        return failure("request_cancelled", "The request was cancelled while waiting for provider " + member.provider(),
                499, List.copyOf(attempts.providers), attempts.calls.get());
    }

    private static Optional<Throwable> blamedOnTheProvider(EmbeddingOutcome outcome) {
        return outcome instanceof EmbeddingOutcome.Failure failure && FailureClassifier.failsOver(failure.error())
                ? Optional.of(new ProviderCallFailedException(failure.error()))
                : Optional.empty();
    }

    private EmbeddingOutcome attribute(EmbeddingOutcome outcome, ChainMember member, Attempts attempts) {
        List<String> chain = List.copyOf(attempts.providers);
        return switch (outcome) {
            case EmbeddingOutcome.Success success ->
                    new EmbeddingOutcome.Success(success.response(), member.provider(), member.model(), attempts.calls.get(), chain);
            case EmbeddingOutcome.Failure failure -> {
                ProviderResponse.ProviderError error = failure.error();
                yield failure(error.errorCode(), error.message(), error.httpStatus(), chain, attempts.calls.get());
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

    private static EmbeddingOutcome.Failure failure(String code, String message, int status, List<String> chain, int calls) {
        return new EmbeddingOutcome.Failure(new ProviderResponse.ProviderError(code, message, status, false, calls, chain, calls));
    }

    private Duration elapsedSince(long startNanos) {
        return Duration.ofNanos(nanoClock.getAsLong() - startNanos);
    }
}
