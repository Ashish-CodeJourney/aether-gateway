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
 * <p>Issue #193: every call is bounded by the {@code response} limit and
 * by what is left of the request's budget, exactly as a chat call that
 * is not streamed is in {@link ResilientRouter}.
 */
public class ResilientEmbeddingRouter implements EmbeddingUseCase {

    private final RoutingSource routingSource;
    private final CircuitBreakerRegistry breakerRegistry;
    private final BulkheadRegistry bulkheadRegistry;
    private final RetryBackoff retryBackoff;
    private final int maxRetriesPerProvider;
    private final RequestLimits limits;
    private final BreakerHintGateway breakerHintGateway;
    private final UpstreamCalls calls;
    private final LongSupplier nanoClock;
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
        this(routingSource, breakerRegistry, bulkheadRegistry, retryBackoff, maxRetriesPerProvider, limits, limits.request(),
                breakerHintGateway, UpstreamCalls.cutOnTime());
    }

    /** As above on a clock that is not the wall clock: calls run on the caller's thread and are judged when they return. */
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryBackoff retryBackoff,
            int maxRetriesPerProvider,
            UpstreamTimeouts limits,
            BreakerHintGateway breakerHintGateway,
            LongSupplier nanoClock) {
        this(routingSource, breakerRegistry, bulkheadRegistry, retryBackoff, maxRetriesPerProvider, limits, limits.request(),
                breakerHintGateway, UpstreamCalls.judgedOn(nanoClock));
    }

    /** The default limits with {@code totalTimeoutBudget} as the time a whole request has. */
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryBackoff retryBackoff,
            int maxRetriesPerProvider,
            Duration totalTimeoutBudget,
            BreakerHintGateway breakerHintGateway) {
        this(routingSource, breakerRegistry, bulkheadRegistry, retryBackoff, maxRetriesPerProvider, UpstreamTimeouts.DEFAULTS,
                totalTimeoutBudget, breakerHintGateway, UpstreamCalls.cutOnTime());
    }

    /** {@code nanoClock}: the clock the limits are measured on, as in {@link ResilientRouter}. */
    public ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryBackoff retryBackoff,
            int maxRetriesPerProvider,
            Duration totalTimeoutBudget,
            BreakerHintGateway breakerHintGateway,
            LongSupplier nanoClock) {
        this(routingSource, breakerRegistry, bulkheadRegistry, retryBackoff, maxRetriesPerProvider, UpstreamTimeouts.DEFAULTS,
                totalTimeoutBudget, breakerHintGateway, UpstreamCalls.judgedOn(nanoClock));
    }

    private ResilientEmbeddingRouter(
            RoutingSource routingSource,
            CircuitBreakerRegistry breakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryBackoff retryBackoff,
            int maxRetriesPerProvider,
            UpstreamTimeouts limits,
            Duration requestBudget,
            BreakerHintGateway breakerHintGateway,
            UpstreamCalls calls) {
        this.routingSource = routingSource;
        this.breakerRegistry = breakerRegistry;
        this.bulkheadRegistry = bulkheadRegistry;
        this.retryBackoff = retryBackoff;
        this.maxRetriesPerProvider = maxRetriesPerProvider;
        this.limits = new RequestLimits(limits, requestBudget, routingSource);
        this.breakerHintGateway = breakerHintGateway;
        this.calls = calls;
        this.nanoClock = calls.nanoClock();
    }

    private static final class Attempts {
        private final List<String> providers = new ArrayList<>();
        private final AtomicInteger calls = new AtomicInteger();
        private boolean anySupported;
        private ProviderResponse.ProviderError lastCallTimedOut;
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        Optional<RouteConfig> route = routingSource.routeFor(request.model());
        if (route.isEmpty()) {
            return failure("unknown_route", "No route configured for model " + request.model(), 400, List.of(), 0);
        }

        TimeoutBudget budget = new TimeoutBudget(limits.requestBudgetOf(route.get()));
        Attempts attempts = new Attempts();
        for (ChainMember member : routeResolver.resolveAttemptOrder(route.get(), random)) {
            if (budget.isExhausted()) {
                break;
            }
            Optional<ProviderAdapter> adapter = routingSource.adapterFor(member.provider());
            if (adapter.isEmpty()) {
                continue;
            }
            attempts.providers.add(member.provider());
            Optional<EmbeddingOutcome> outcome = attemptMember(request.withModel(member.model()), route.get(), member, adapter.get(), budget, attempts);
            if (outcome.isPresent()) {
                return outcome.get();
            }
        }

        if (!attempts.anySupported && !attempts.providers.isEmpty()) {
            return failure(EmbeddingOutcome.EMBEDDINGS_NOT_SUPPORTED,
                    "Route " + request.model() + " has no provider that supports embeddings (attempted: " + attempts.providers + ")",
                    400, attempts.providers, attempts.calls.get());
        }
        return new EmbeddingOutcome.Failure(limits.chainExhausted(request.model(), attempts.providers, attempts.calls.get(), route.get(), budget,
                Optional.ofNullable(attempts.lastCallTimedOut)));
    }

    /** Empty means "this member is exhausted or cannot serve embeddings; move on to the next one". */
    private Optional<EmbeddingOutcome> attemptMember(
            EmbeddingRequest downstreamRequest, RouteConfig route, ChainMember member, ProviderAdapter adapter,
            TimeoutBudget budget, Attempts attempts) {
        Duration responseLimit = limits.of(route, member).response();
        CircuitBreaker breaker = breakerFor(member);
        Bulkhead bulkhead = bulkheadRegistry.bulkhead(member.provider());
        int retries = 0;
        while (!budget.isExhausted()) {
            long start = nanoClock.getAsLong();
            AttemptLimit limit = AttemptLimit.of(UpstreamLimit.RESPONSE, responseLimit, budget, limits.requestBudgetOf(route));
            EmbeddingOutcome outcome;
            boolean cutAtItsLimit = false;
            try {
                // Retryable failures are handed to the breaker as
                // exceptions purely so it counts them, as in ResilientRouter.
                outcome = calls.call(() -> {
                    attempts.calls.incrementAndGet();
                    return adapter.embed(downstreamRequest);
                }, bulkhead, breaker, limit.duration(), ResilientEmbeddingRouter::blamedOnTheProvider);
            } catch (UpstreamCalls.TimedOut e) {
                outcome = new EmbeddingOutcome.Failure(limit.timedOut(member.provider()));
                cutAtItsLimit = true;
            } catch (UpstreamCalls.Cancelled e) {
                return Optional.of(failure("request_cancelled", "The request was cancelled while waiting for provider " + member.provider(),
                        499, List.copyOf(attempts.providers), attempts.calls.get()));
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
            if (outcome instanceof EmbeddingOutcome.Failure failure && FailureClassifier.failsOver(failure.error())) {
                attempts.lastCallTimedOut = RequestLimits.timeoutIn(failure.error()).orElse(null);
                retries++;
                if (retries > maxRetriesPerProvider || budget.isExhausted()) {
                    publishIfOpen(breaker, member);
                    return Optional.empty();
                }
                sleepUninterruptibly(retryBackoff.delayMillis(retries, random));
                continue;
            }
            return Optional.of(attribute(outcome, member, attempts));
        }
        return Optional.empty();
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
        return new EmbeddingOutcome.Failure(new ProviderResponse.ProviderError(code, message, status, false, calls, chain));
    }

    private Duration elapsedSince(long startNanos) {
        return Duration.ofNanos(nanoClock.getAsLong() - startNanos);
    }

    private static void sleepUninterruptibly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
