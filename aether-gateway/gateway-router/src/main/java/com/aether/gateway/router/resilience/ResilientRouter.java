package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EndedBy;
import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.RouteResolver;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.TimeoutBudget;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.domain.ToolsNotSupportedException;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.context.CallerContext;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.router.resilience.EndInDoubt.NoCredentials;
import com.aether.gateway.router.resilience.ParameterSupport.Ignored;
import com.aether.gateway.router.routing.BuiltByItsFirstCall.WouldIgnoreParameterException;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Resolves a route, walks its attempt order (weighted members first, then
 * the strict fallbacks), and for each candidate applies a circuit breaker
 * keyed by (provider, model), not provider alone, plus a bulkhead keyed by
 * provider, retrying transient failures with full-jitter backoff up to a
 * cap before failing over to the next chain member. A request-level timeout
 * budget is spent across every attempt, including failovers. Terminal
 * failures return immediately with no retry or failover.
 *
 * <p>A parameter a provider has no equivalent for is reported on the
 * attempt and on the answer. When the request is strict about its
 * parameters, a provider that would ignore one is passed over instead,
 * and a request no provider on the route can serve in full is refused
 * with {@code 400 unsupported_parameter} before anything is called.
 *
 * <p>Every attempt is bounded in time, whatever the adapter does. A call
 * that is not streamed has its {@code response} limit, a stream has
 * {@code firstChunk} and then {@code streamIdle} between chunks, and
 * none gets more than what is left of the request's budget. An attempt
 * cut at its limit is a {@code 504 provider_timeout}: the upstream call
 * is cancelled, the failure counts against the provider's breaker, and
 * the request fails over without a second try on that provider. See
 * {@link UpstreamCalls} for how the time is kept.
 *
 * <p>A provider that says how long to wait ({@code Retry-After}) does not
 * hold a request up while another provider can be called: the request
 * moves on at once. Only when none can, it is asked again after that
 * wait, if {@link RetryRules} and the request's budget allow it. Other
 * requests prefer another provider until the wait is over; see
 * {@link ChainWalk}. When every provider has failed, the
 * error carries the shortest of the waits they asked for, unless one of
 * them failed in a passing way without asking for any.
 */
public class ResilientRouter implements ChatCompletionUseCase, ChatStreamUseCase {

    // What the deprecated attemptCount has always said for a request no
    // route matched; no provider is called, so upstreamAttempts is 0.
    private static final int UNKNOWN_ROUTE_ATTEMPT_COUNT = 1;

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
    private final ParameterSupport parameters;
    private final RouteResolver routeResolver = new RouteResolver();
    private final Random random = new Random();

    /**
     * The router the gateway and the starter build: {@code limits} are
     * the global ones, which a provider or a route may replace for
     * itself in routing.yaml, and every attempt is cut when its limit
     * passes.
     */
    public ResilientRouter(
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
    public ResilientRouter(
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
    public ResilientRouter(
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
    public ResilientRouter(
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
    public ResilientRouter(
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
    public ResilientRouter(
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
     * The global limits, judged on {@code nanoClock}. For tests that
     * simulate slow providers without sleeping, such as the TestKit's.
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
    public ResilientRouter(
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
     * whole request has. Every attempt is cut when its limit passes,
     * which attempts made through this constructor were not before 1.7.
     */
    public ResilientRouter(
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
     * time was read from, and no attempt had a limit. Since 1.7 the
     * default limits are judged as described, and a request that runs
     * out of time ends as {@code 504 provider_timeout}.
     *
     * @deprecated pass the limits themselves: use the constructor that
     *     takes an {@link UpstreamTimeouts} and a clock, which does the
     *     same with limits of your choosing.
     */
    @Deprecated(since = "1.7")
    public ResilientRouter(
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

    private ResilientRouter(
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

    private ResilientRouter(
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
        this.parameters = new ParameterSupport(routingSource);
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
    public ProviderResponse complete(ChatCompletionRequest request) {
        return complete(request, ProviderAttemptObserver.NOOP);
    }

    @Override
    public ProviderResponse complete(ChatCompletionRequest request, ProviderAttemptObserver observer) {
        ProviderAttemptObserver attempts = ContainedAttemptObserver.around(observer);
        RouteConfig route = routingSource.routeFor(request.model()).orElse(null);
        if (route == null) {
            return unknownRoute(request.model());
        }

        List<ChainMember> members = routeResolver.resolveAttemptOrder(route, random);
        List<ChainMember> order = parameters.eligible(request, members);
        if (order.isEmpty() && !members.isEmpty()) {
            return parameters.refusal(request, members);
        }
        TimeoutBudget budget = new TimeoutBudget(limits.requestBudgetOf(route));
        EndInDoubt endInDoubt = new EndInDoubt(nanoClock);
        try {
            return walk(request, route, members, order, budget, attempts, endInDoubt);
        } finally {
            endInDoubt.theRequestMovedOn();
        }
    }

    private ProviderResponse walk(ChatCompletionRequest request, RouteConfig route, List<ChainMember> members, List<ChainMember> order,
                                  TimeoutBudget budget, ProviderAttemptObserver attempts, EndInDoubt endInDoubt) {
        AtomicInteger attemptNumbers = new AtomicInteger();
        AtomicReference<ProviderResponse.ProviderError> lastCallTimedOut = new AtomicReference<>();
        AtomicInteger upstreamCalls = new AtomicInteger();
        WaitsAskedFor waits = new WaitsAskedFor(nanoClock);
        LeftAlone.ForOneRequest leaveAlone = leftAlone.forRequest(order, routingSource, request.attribution().apiKeyId());
        ChainWalk walk = new ChainWalk(order, nanoClock, onPassedOver);

        while (!budget.isExhausted()) {
            ChainWalk.Step step = walk.next().orElse(null);
            if (step == null) {
                break;
            }
            ChainMember member = step.member();
            // No manual "if OPEN, skip" pre-check here: that would read
            // breaker.getState() once and never call the breaker again
            // for an OPEN member, so it could never observe Resilience4j's
            // own lazy OPEN -> HALF_OPEN transition (which only evaluates
            // when a call is actually attempted) and would stay stuck
            // OPEN forever even after the provider recovers. Instead,
            // attemptWithRetry always calls breaker.executeSupplier(...),
            // and CallNotPermittedException (thrown when the breaker
            // genuinely still blocks calls) is what signals "skip this
            // member", exactly like a real permission check should.
            CircuitBreaker breaker = breakerFor(member);
            ProviderAdapter adapter = routingSource.adapterFor(member.provider()).orElse(null);
            if (adapter == null) {
                continue;
            }
            Bulkhead bulkhead = bulkheadRegistry.bulkhead(member.provider());
            AttemptContext context = new AttemptContext(attempts, attemptNumbers, upstreamCalls, walk, leaveAlone,
                    limits.of(route, member).response(), limits.requestBudgetOf(route), lastCallTimedOut, waits,
                    parameters.asFarAsKnown(adapter, member, request), endInDoubt, other -> parameters.isKnownToBeEligible(request, other));
            if (context.leavesForLast(step)) {
                continue;
            }
            Optional<Duration> wait = waitFor(step, breaker, bulkhead, budget);
            if (wait.isEmpty()) {
                continue;
            }
            if (step.failures() > 0) {
                try {
                    calls.waitBeforeARetry(wait.get());
                } catch (UpstreamCalls.Cancelled e) {
                    return attributeResponse(cancelledWhileCalling(member), member, step.failures(), context);
                }
            }
            walk.trying(member);
            ProviderResponse outcome = attemptWithRetry(request, members, step, adapter, breaker, bulkhead, budget, context);
            if (outcome != null) {
                return outcome;
            }
            // outcome == null means this chain member is exhausted (retries used up,
            // breaker rejected the call, or bulkhead was full); move to the next member.
        }

        return limits.chainExhausted(request.model(), walk, walk.membersTried(), upstreamCalls.get(), route, budget,
                Optional.ofNullable(lastCallTimedOut.get()), waits.shortest());
    }

    private ProviderResponse attemptWithRetry(
            ChatCompletionRequest request, List<ChainMember> members, ChainWalk.Step step, ProviderAdapter adapter,
            CircuitBreaker breaker, Bulkhead bulkhead, TimeoutBudget budget, AttemptContext firstTry) {

        AttemptContext context = firstTry;
        ChainMember member = step.member();
        int attempt = step.failures();
        while (!budget.isExhausted()) {
            long start = nanoClock.getAsLong();
            ProviderAttemptObserver.InFlightAttempt inFlight = context.start(member);
            AttemptLimit limit = AttemptLimit.of(UpstreamLimit.RESPONSE, context.responseLimit(), budget, context.requestBudget());
            ProviderResponse response;
            boolean cutAtItsLimit = false;
            try {
                // adapter.invoke() returns failures as ProviderResponse
                // values, never exceptions (ADR-005-style: the domain
                // models failure as data). Resilience4j's breaker only
                // counts exceptions as failures, so a retryable
                // ProviderError is handed to it as one, purely so the
                // breaker's failure-rate tracking sees it. Terminal
                // errors (not the provider's fault) and successes count
                // as breaker successes.
                ChatCompletionRequest downstreamRequest = request.withModel(member.model());
                response = calls.call(() -> adapter.invoke(downstreamRequest), bulkhead, breaker, limit.duration(),
                        ResilientRouter::blamedOnTheProvider, ResilientRouter::saysNothingAboutTheProvidersHealth);
                // a provider with no credentials answers without calling anything
                if (!hasNoCredentials(response)) {
                    context.callsUpstream(member);
                }
            } catch (WouldIgnoreParameterException e) {
                budget.spend(elapsedSince(start));
                Optional<ProviderResponse.ProviderError> refusal = context.notEligible(request, members, member, attempt, parameters);
                inFlight.ended(refusal.isPresent()
                        ? AttemptOutcome.failed(AttemptOutcome.WOULD_IGNORE_PARAMETER)
                        : context.movedOn(AttemptOutcome.WOULD_IGNORE_PARAMETER, budget.isExhausted()));
                if (refusal.isPresent()) {
                    return refusal.get();
                }
                AttemptContext current = context;
                return context.answerOfTheLastOne()
                        .map(last -> attributeResponse(last.failure().asProviderError(), last.member(), last.tries(), current))
                        .orElse(null);
            } catch (UpstreamCalls.TimedOut e) {
                context.callsUpstream(member);
                response = limit.timedOut(member.provider());
                cutAtItsLimit = true;
            } catch (UpstreamCalls.Cancelled e) {
                if (e.whileCallingTheProvider()) {
                    context.callsUpstream(member);
                }
                inFlight.ended(AttemptOutcome.failed(CANCELLED));
                return attributeResponse(cancelledWhileCalling(member), member, attempt + 1, context);
            } catch (CallNotPermittedException e) {
                context.moveOn(inFlight, "circuit_open", budget.isExhausted());
                budget.spend(elapsedSince(start));
                if (breaker.getState() == CircuitBreaker.State.OPEN) {
                    breakerJustOpened(member);
                }
                return null;
            } catch (BulkheadFullException e) {
                context.moveOn(inFlight, "bulkhead_full", budget.isExhausted());
                budget.spend(elapsedSince(start));
                return null;
            } catch (RuntimeException | Error e) {
                inFlight.ended(AttemptOutcome.failed(e.getClass().getSimpleName()));
                throw e;
            }
            budget.spend(cutAtItsLimit ? limit.duration() : elapsedSince(start));

            if (response instanceof ProviderResponse.ProviderError missing && hasNoCredentials(response)) {
                // Issue #198: nothing was called, so there is nothing to
                // retry; the next member has credentials of its own.
                context.moveOn(inFlight, UpstreamFailure.CREDENTIALS_MISSING, Optional.empty(), false,
                        Optional.of(new NoCredentials(member, UpstreamFailure.from(missing), attempt + 1)));
                return context.walk().isAtItsEnd()
                        ? attributeResponse(response, member, attempt + 1, context)
                        : null;
            }

            if (response instanceof ProviderResponse.ProviderError error && FailureClassifier.failsOver(error)) {
                context.lastCallTimedOut().set(RequestLimits.timeoutIn(error).orElse(null));
                context.waits().failed(member, error);
                context.leaveAlone().askedToWait(member, error.retryAfter());
                attempt++;
                Optional<Duration> wait = context.walk().waitBeforeAnotherTry(retries, member, attempt,
                        FailureClassifier.retriesOnTheSameProvider(error), error.retryAfter(), budget, new Door(breaker, openCircuits, bulkhead));
                if (wait.isEmpty()) {
                    context.moveOn(inFlight, error.errorCode(), error.retryAfter(), budget.isExhausted(), Optional.empty());
                    if (breaker.getState() == CircuitBreaker.State.OPEN) {
                        breakerJustOpened(member);
                    }
                    return null;
                }
                inFlight.ended(AttemptOutcome.failedOver(error.errorCode()).withRetryAfter(error.retryAfter()));
                try {
                    calls.waitBeforeARetry(wait.get());
                } catch (UpstreamCalls.Cancelled e) {
                    return attributeResponse(cancelledWhileCalling(member), member, attempt, context);
                }
                context = context.ignoring(parameters.nowThatItWasCalled(context.ignored(), adapter, member, request));
                continue;
            }

            inFlight.ended(outcomeOf(response));
            return attributeResponse(response, member, attempt + 1,
                    context.ignoring(parameters.nowThatItWasCalled(context.ignored(), adapter, member, request)));
        }
        return null;
    }

    private static boolean saysNothingAboutTheProvidersHealth(ProviderResponse response) {
        return response instanceof ProviderResponse.ProviderError error && FailureClassifier.saysNothingAboutTheProvidersHealth(error);
    }

    private static Optional<Throwable> blamedOnTheProvider(ProviderResponse response) {
        return response instanceof ProviderResponse.ProviderError error && FailureClassifier.failsOver(error)
                ? Optional.of(new ProviderCallFailedException(error))
                : Optional.empty();
    }

    /** Waiting does not help a request that would fail again, whatever its adapter reported. */
    private static ProviderStreamException withoutAWait(ProviderStreamException terminal) {
        return terminal.retryAfter().isEmpty()
                ? terminal
                : UpstreamFailure.from(terminal).withRetryAfter(Optional.empty()).asStreamException();
    }

    private static final String CANCELLED = "cancelled";
    private static final Ignored NOTHING_IGNORED = new Ignored(Set.of(), false);

    /** What a caller that has stopped waiting would be told; it ends the walk without another provider being tried. */
    private static ProviderResponse.ProviderError cancelledWhileCalling(ChainMember member) {
        return new ProviderResponse.ProviderError("request_cancelled",
                "The request was cancelled while waiting for provider " + member.provider(), 499, false);
    }

    /** The error a call that is not streamed answers with, so that a reader of the stream is told the same. */
    private static ProviderStreamException asStreamException(ToolsNotSupportedException refusal) {
        return new ProviderStreamException(400, ToolsNotSupportedException.ERROR_CODE, refusal.getMessage(), false);
    }

    private static boolean hasNoCredentials(ProviderResponse response) {
        return response instanceof ProviderResponse.ProviderError error && FailureClassifier.isMissingCredentials(error);
    }

    private static AttemptOutcome outcomeOf(ProviderResponse response) {
        return response instanceof ProviderResponse.ProviderError error
                ? AttemptOutcome.failed(error.errorCode())
                : AttemptOutcome.served();
    }

    private static String errorTypeOf(Throwable failure) {
        return failure instanceof ProviderStreamException providerFailure
                ? providerFailure.errorCode()
                : failure.getClass().getSimpleName();
    }

    /**
     * {@code numbers} counts the attempts reported to the observer, which
     * include one turned away by an open circuit or a full bulkhead;
     * {@code upstreamCalls} counts only the calls that reached a provider,
     * one that was cut at its limit included.
     */
    private record AttemptContext(ProviderAttemptObserver attempts, AtomicInteger numbers, AtomicInteger upstreamCalls, ChainWalk walk,
                                  LeftAlone.ForOneRequest leaveAlone,
                                  Duration responseLimit, Duration requestBudget,
                                  AtomicReference<ProviderResponse.ProviderError> lastCallTimedOut, WaitsAskedFor waits,
                                  Ignored ignored, EndInDoubt endInDoubt, Predicate<ChainMember> knownToBeEligible) {

        Set<RequestParameter> ignoredParameters() {
            return ignored.parameters();
        }

        /**
         * The provider was built for this request, and only then was it
         * known that the request may not be sent to it. It is taken back
         * out of the walk, as if the chain had been resolved knowing it.
         *
         * @return the refusal of the request when no other provider is left that it may be sent to
         */
        Optional<ProviderResponse.ProviderError> notEligible(ChatCompletionRequest request, List<ChainMember> members, ChainMember member,
                                                             int failuresBefore, ParameterSupport parameters) {
            if (failuresBefore == 0) {
                walk.notEligible(member);
            }
            if (!parameters.eligible(request, members).isEmpty()) {
                return Optional.empty();
            }
            ProviderResponse.ProviderError refusal = parameters.refusal(request, members);
            return Optional.of(new ProviderResponse.ProviderError(refusal.errorCode(), refusal.message(), refusal.httpStatus(), false,
                    walk.membersTried(), walk.providersTried(), upstreamCalls.get()));
        }

        /** Whether others are tried before this provider, because it asked an earlier request to come back later than now. */
        boolean leavesForLast(ChainWalk.Step step) {
            Optional<Duration> timeLeft = step.isFirstTry() ? leaveAlone.timeLeft(step.member()) : Optional.empty();
            timeLeft.ifPresent(left -> waits.leftAlone(step.member(), left));
            if (timeLeft.isEmpty() || walk.isAtItsEnd()) {
                return false;
            }
            start(step.member()).ended(AttemptOutcome.failedOver(AttemptOutcome.WAITING_RETRY_AFTER).withRetryAfter(timeLeft));
            walk.leaveForLast(step.member());
            return true;
        }

        AttemptContext ignoring(Ignored ignored) {
            return new AttemptContext(attempts, numbers, upstreamCalls, walk, leaveAlone, responseLimit, requestBudget, lastCallTimedOut, waits,
                    ignored, endInDoubt, knownToBeEligible);
        }

        ProviderAttemptObserver.InFlightAttempt start(ChainMember member) {
            ProviderAttemptObserver.InFlightAttempt started =
                    attempts.started(new ProviderAttempt(member.provider(), member.model(), numbers.incrementAndGet(), ignoredParameters()));
            return new ProviderAttemptObserver.InFlightAttempt() {
                @Override
                public void ended(AttemptOutcome outcome) {
                    if (!isPassedOverForAParameter(outcome)) {
                        endInDoubt.theRequestMovedOn();
                    }
                    started.ended(outcome);
                }

                @Override
                public void endedEarlier(AttemptOutcome outcome, Duration ago) {
                    started.endedEarlier(outcome, ago);
                }
            };
        }

        private static boolean isPassedOverForAParameter(AttemptOutcome outcome) {
            return outcome.errorType().filter(AttemptOutcome.WOULD_IGNORE_PARAMETER::equals).isPresent();
        }

        void callsUpstream(ChainMember member) {
            upstreamCalls.incrementAndGet();
            walk.called(member);
        }

        AttemptOutcome movedOn(String errorType, boolean budgetExhausted) {
            return walk.isAtItsEnd() || budgetExhausted ? AttemptOutcome.failed(errorType) : AttemptOutcome.failedOver(errorType);
        }

        void moveOn(ProviderAttemptObserver.InFlightAttempt attempt, String errorType, boolean budgetExhausted) {
            moveOn(attempt, errorType, Optional.empty(), budgetExhausted, Optional.empty());
        }

        /** The request leaves this attempt's provider. Its end is reported now, or once it is known whether another provider follows. */
        void moveOn(ProviderAttemptObserver.InFlightAttempt attempt, String errorType, Optional<Duration> retryAfter, boolean budgetExhausted,
                    Optional<NoCredentials> answerIfItIsTheLast) {
            if (walk.isAtItsEnd() || budgetExhausted || walk.goesOnAfterThis(knownToBeEligible)) {
                attempt.ended(movedOn(errorType, budgetExhausted).withRetryAfter(retryAfter));
            } else {
                endInDoubt.keep(attempt, errorType, retryAfter, answerIfItIsTheLast);
            }
        }

        /** After a provider was taken out of the walk: the answer of the one tried before it, if that turns out to have been the last. */
        Optional<NoCredentials> answerOfTheLastOne() {
            return walk.isAtItsEnd() ? endInDoubt.theRequestWasOver() : Optional.empty();
        }
    }

    /** The wait before this step, taken from the request's time; empty when it is not to be made and the walk goes on without the step. */
    private Optional<Duration> waitFor(ChainWalk.Step step, CircuitBreaker breaker, Bulkhead bulkhead, TimeoutBudget budget) {
        return Optional.of(step.waitFrom(nanoClock.getAsLong()))
                .filter(new Door(breaker, openCircuits, bulkhead)::isOpenAfter)
                .flatMap(wait -> Retries.spend(wait, budget));
    }

    /** Attaches which member of the chain ended the request, by its answer or its failure, and what was tried up to then. */
    private ProviderResponse attributeResponse(ProviderResponse response, ChainMember endedBy, int triesOnThisProvider, AttemptContext context) {
        List<String> failoverChain = context.walk().providersTried();
        int upstreamAttempts = context.upstreamCalls().get();
        return switch (response) {
            case ProviderResponse.Completion completion ->
                    new ProviderResponse.Completion(completion.response(), endedBy.provider(), triesOnThisProvider, failoverChain, upstreamAttempts,
                            endedBy.model(), false, context.ignoredParameters());
            case ProviderResponse.ProviderError error ->
                    new ProviderResponse.ProviderError(error.errorCode(), error.message(), error.httpStatus(), error.retryable(),
                            triesOnThisProvider, failoverChain, upstreamAttempts)
                            .withUsage(error.usage())
                            .withEndedBy(Optional.of(EndedBy.of(endedBy)));
            case ProviderResponse.StreamChunk chunk -> chunk;
        };
    }

    /**
     * Streaming counterpart of {@link #complete}: the same chain walk,
     * breakers, bulkheads, retries and timeout budget, applied only up to
     * a stream's first chunk. A {@link ProviderStreamException} before
     * that fails over by the same rule as a {@code ProviderError}
     * ({@link FailureClassifier#failsOver}); once a chunk has reached the
     * caller the stream is committed to that provider, because switching
     * mid-stream would duplicate or corrupt output already sent to the
     * client. A later failure that is the provider's fault still counts
     * against its breaker.
     *
     * <p>Nothing happens before the stream is subscribed to: no provider
     * is chosen or called, no bulkhead slot or circuit breaker permission
     * is taken, no attempt is reported and no limit starts to run, so a
     * stream that is dropped unread costs nothing. Each subscription is a
     * request of its own, and {@link AttributedStream#attribution()}
     * speaks of the latest. A failure that an adapter throws is the same
     * as one its stream reports: a {@code ProviderStreamException} fails
     * over by the rule above, a {@code ToolsNotSupportedException} becomes
     * the {@code ProviderStreamException} with its code, which is what
     * {@link #complete} answers with, and anything else counts against the
     * breaker and fails the subscription as {@link #complete} throws it. Only the caller's interruption is
     * looked at when the stream is asked for: a caller that has already
     * gone away gets a stream that ends as {@code request_cancelled}.
     */
    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> stream(ChatCompletionRequest request) {
        return stream(request, ProviderAttemptObserver.NOOP);
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> stream(ChatCompletionRequest request, ProviderAttemptObserver observer) {
        ProviderAttemptObserver attempts = ContainedAttemptObserver.around(observer);
        AtomicReference<StreamAttribution> attribution = new AtomicReference<>();
        if (Thread.currentThread().isInterrupted()) {
            return new RoutedStream(JdkFlowAdapter.publisherToFlowPublisher(cancelledBeforeAnyProvider(attribution)), attribution);
        }
        Flux<ProviderResponse.StreamChunk> chunks = Flux.defer(() -> {
            attribution.set(null);
            return routingSource.routeFor(request.model())
                    .map(route -> routedStream(request, route, attribution, attempts))
                    .orElseGet(() -> unknownRouteStream(request.model(), attribution));
        });
        return new RoutedStream(JdkFlowAdapter.publisherToFlowPublisher(chunks), attribution);
    }

    private Flux<ProviderResponse.StreamChunk> routedStream(ChatCompletionRequest request, RouteConfig route,
                                                            AtomicReference<StreamAttribution> attribution, ProviderAttemptObserver attempts) {
        List<ChainMember> members = routeResolver.resolveAttemptOrder(route, random);
        List<ChainMember> order = parameters.eligible(request, members);
        if (order.isEmpty() && !members.isEmpty()) {
            ProviderResponse.ProviderError refusal = parameters.refusal(request, members);
            attribution.set(new StreamAttribution(null, 0, List.of()));
            return Flux.error(new ProviderStreamException(refusal.httpStatus(), refusal.errorCode(), refusal.message(), false));
        }
        StreamWalk walk = new StreamWalk(request, route, members, order, attribution, attempts);
        return Flux.defer(walk::nextStep).doOnTerminate(walk.endInDoubt::theRequestMovedOn).doOnCancel(walk::givenUp);
    }

    private Flux<ProviderResponse.StreamChunk> unknownRouteStream(String model, AtomicReference<StreamAttribution> attribution) {
        ProviderResponse.ProviderError error = unknownRoute(model);
        attribution.set(new StreamAttribution(null, UNKNOWN_ROUTE_ATTEMPT_COUNT, error.failoverChain(), error.upstreamAttempts()));
        return Flux.error(new ProviderStreamException(error.httpStatus(), error.errorCode(), error.message(), false));
    }

    /** A caller that has stopped waiting before the walk began: no provider is called and nothing is held against one. */
    private static Flux<ProviderResponse.StreamChunk> cancelledBeforeAnyProvider(AtomicReference<StreamAttribution> attribution) {
        attribution.set(new StreamAttribution(null, 0, List.of()));
        return Flux.error(new ProviderStreamException(499, "request_cancelled",
                "The request was cancelled before a provider was called", false));
    }

    private record RoutedStream(
            Flow.Publisher<ProviderResponse.StreamChunk> chunks,
            AtomicReference<StreamAttribution> settled) implements AttributedStream {

        @Override
        public void subscribe(Flow.Subscriber<? super ProviderResponse.StreamChunk> subscriber) {
            chunks.subscribe(subscriber);
        }

        @Override
        public Optional<StreamAttribution> attribution() {
            return Optional.ofNullable(settled.get());
        }
    }

    /** One request's walk along its chain; members are tried one after another, never concurrently. */
    private final class StreamWalk {
        private final ChatCompletionRequest request;
        private final RouteConfig route;
        private final List<ChainMember> members;
        private final ChainWalk walk;
        private final LeftAlone.ForOneRequest leaveAlone;
        private final AtomicReference<StreamAttribution> attribution;
        private final TimeoutBudget budget;
        private final AtomicReference<ProviderResponse.ProviderError> lastCallTimedOut = new AtomicReference<>();
        private final ProviderAttemptObserver attempts;
        private final AtomicInteger attemptNumbers = new AtomicInteger();
        private final AtomicInteger upstreamCalls = new AtomicInteger();
        private final WaitsAskedFor waits = new WaitsAskedFor(nanoClock);
        private final EndInDoubt endInDoubt = new EndInDoubt(nanoClock);
        // Of the thread that subscribed. A retry or a failover runs on the
        // thread the failure or the end of a wait came on.
        private final CallerContext caller = CallerContext.capture();
        // What a reader that gives up is told. The walk itself is only ever
        // touched by the thread carrying the stream, so the cancelling thread
        // reads this copy of it instead. Null once the reader has given up:
        // no provider is called after that, so the copy it read is complete.
        private final AtomicReference<StreamAttribution> soFar = new AtomicReference<>(new StreamAttribution(null, 0, List.of()));

        StreamWalk(ChatCompletionRequest request, RouteConfig route, List<ChainMember> members, List<ChainMember> order,
                   AtomicReference<StreamAttribution> attribution, ProviderAttemptObserver attempts) {
            this.request = request;
            this.route = route;
            this.members = members;
            this.budget = new TimeoutBudget(limits.requestBudgetOf(route));
            this.walk = new ChainWalk(order, nanoClock, onPassedOver);
            this.leaveAlone = leftAlone.forRequest(order, routingSource, request.attribution().apiKeyId());
            this.attribution = attribution;
            this.attempts = attempts;
        }

        private AttemptContext context(Ignored ignored) {
            return new AttemptContext(attempts, attemptNumbers, upstreamCalls, walk, leaveAlone, null, null, lastCallTimedOut, waits,
                    ignored, endInDoubt, other -> parameters.isKnownToBeEligible(request, other));
        }

        Flux<ProviderResponse.StreamChunk> nextStep() {
            ChainWalk.Step step = budget.isExhausted() ? null : walk.next().orElse(null);
            if (step == null) {
                return allMembersFailed();
            }
            ChainMember member = step.member();
            CircuitBreaker breaker = breakerFor(member);
            ProviderAdapter adapter = routingSource.adapterFor(member.provider()).orElse(null);
            if (adapter == null) {
                return nextStep();
            }
            Ignored ignored = parameters.asFarAsKnown(adapter, member, request);
            if (context(ignored).leavesForLast(step)) {
                return nextStep();
            }
            Optional<Duration> wait = waitFor(step, breaker, bulkheadRegistry.bulkhead(member.provider()), budget);
            if (wait.isEmpty()) {
                return nextStep();
            }
            if (step.failures() == 0) {
                walk.trying(member);
                return attempt(member, adapter, breaker, ignored, 1);
            }
            publish(member);
            return calls.waitedBeforeARetry(wait.get()).thenMany(Flux.defer(() -> {
                walk.trying(member);
                return attempt(member, adapter, breaker, ignored, step.failures() + 1);
            }));
        }

        private Flux<ProviderResponse.StreamChunk> attempt(
                ChainMember member, ProviderAdapter adapter, CircuitBreaker breaker, Ignored ignored, int attemptNumber) {
            if (budget.isExhausted()) {
                return allMembersFailed();
            }
            Bulkhead bulkhead = bulkheadRegistry.bulkhead(member.provider());
            if (!bulkhead.tryAcquirePermission()) {
                // An interrupted caller is refused a slot whether or not
                // one is free, so the refusal says nothing about the provider.
                if (Thread.currentThread().isInterrupted()) {
                    return cancelled(member, attemptNumber);
                }
                turnedAway(member, "bulkhead_full", ignored);
                return nextStep();
            }
            // tryAcquirePermission(), not getState(): it evaluates
            // Resilience4j's lazy OPEN -> HALF_OPEN transition, so a
            // recovered provider is re-probed (see complete()).
            if (!breaker.tryAcquirePermission()) {
                bulkhead.onComplete();
                if (breaker.getState() == CircuitBreaker.State.OPEN) {
                    breakerJustOpened(member);
                }
                turnedAway(member, "circuit_open", ignored);
                return nextStep();
            }
            upstreamCalls.incrementAndGet();
            if (!publish(member)) {
                breaker.releasePermission();
                bulkhead.onComplete();
                return Flux.empty();
            }
            UpstreamTimeouts memberLimits = limits.of(route, member);
            AttemptLimit firstChunk = AttemptLimit.of(UpstreamLimit.FIRST_CHUNK, memberLimits.firstChunk(), budget, limits.requestBudgetOf(route));
            AttemptLimit betweenChunks = AttemptLimit.betweenChunks(memberLimits.streamIdle());
            AttemptContext context = context(ignored);
            StreamAttempt streamAttempt = new StreamAttempt(breaker, bulkhead, context.start(member), nanoClock, firstChunk.duration());
            Flow.Publisher<ProviderResponse.StreamChunk> upstream;
            try {
                upstream = caller.around(caller.get(() -> adapter.invokeStreaming(request.withModel(member.model()))));
            } catch (Throwable thrown) { // a checked exception too, which Kotlin and @SneakyThrows do not declare
                // as in complete(): what it threw may only be the interruption
                if (Thread.currentThread().isInterrupted()) {
                    streamAttempt.ended(AttemptOutcome.failed(CANCELLED));
                    streamAttempt.abandon();
                    return cancelled(member, attemptNumber);
                }
                upstream = JdkFlowAdapter.publisherToFlowPublisher(Flux.error(UpstreamCalls.unchecked(thrown)));
            }
            // The limits sit directly on the provider's stream: cutting
            // it there cancels the upstream call, and what follows sees
            // a timeout as it sees any other failure of the provider.
            return calls.bounded(upstream, streamAttempt.startNanos(),
                            firstChunk.duration(), betweenChunks.duration(),
                            () -> streamAttempt.cutBeforeItsFirstChunk(firstChunk.streamTimedOut(member.provider())),
                            () -> betweenChunks.streamTimedOut(member.provider()))
                    .onErrorMap(ToolsNotSupportedException.class, ResilientRouter::asStreamException)
                    .doOnNext(chunk -> {
                        if (streamAttempt.firstChunk()) {
                            endInDoubt.theRequestMovedOn();
                            walk.called(member);
                            budget.spend(streamAttempt.elapsed());
                            streamAttempt.succeed();
                            settle(member, member.provider(), attemptNumber,
                                    parameters.nowThatItWasCalled(ignored, adapter, member, request).parameters());
                        }
                        if (chunk.usage() != null) {
                            attribution.updateAndGet(served -> served.withUsage(chunk.usage()));
                        }
                    })
                    .doOnComplete(() -> {
                        streamAttempt.ended(AttemptOutcome.served());
                        if (!streamAttempt.sawChunk()) {
                            walk.called(member);
                            budget.spend(streamAttempt.elapsed());
                            streamAttempt.succeed();
                            settle(member, member.provider(), attemptNumber,
                                    parameters.nowThatItWasCalled(ignored, adapter, member, request).parameters());
                        }
                    })
                    .doOnError(failure -> {
                        if (streamAttempt.sawChunk()) {
                            streamAttempt.ended(AttemptOutcome.failed(errorTypeOf(failure)));
                            if (failure instanceof ProviderStreamException providerFailure && FailureClassifier.failsOver(providerFailure)
                                    && !FailureClassifier.saysNothingAboutTheProvidersHealth(providerFailure)) {
                                streamAttempt.failedAfterFirstChunk(providerFailure);
                            }
                        }
                    })
                    .doOnTerminate(streamAttempt::releaseBulkhead)
                    .doOnCancel(() -> {
                        streamAttempt.ended(streamAttempt.sawChunk() ? AttemptOutcome.served() : AttemptOutcome.failed(CANCELLED));
                        streamAttempt.abandon();
                    })
                    .onErrorResume(failure -> !streamAttempt.sawChunk(),
                            failure -> afterFailureBeforeFirstChunk(failure, member, adapter, breaker, ignored, attemptNumber, streamAttempt));
        }

        private Flux<ProviderResponse.StreamChunk> afterFailureBeforeFirstChunk(
                Throwable failure, ChainMember member, ProviderAdapter adapter, CircuitBreaker breaker,
                Ignored ignored, int attemptNumber, StreamAttempt streamAttempt) {
            budget.spend(streamAttempt.spentBeforeItsFirstChunk());
            if (failure instanceof WouldIgnoreParameterException) {
                return withoutTheProvider(member, attemptNumber - 1, streamAttempt);
            }
            if (!(failure instanceof ProviderStreamException providerFailure)) {
                streamAttempt.ended(AttemptOutcome.failed(errorTypeOf(failure)));
                streamAttempt.fail(failure);
                settle(member, null, attemptNumber, Set.of());
                return Flux.error(failure);
            }
            if (FailureClassifier.isMissingCredentials(providerFailure)) {
                // Issue #198: nothing was called. The permission goes
                // back unrecorded and the next member is tried, as in
                // complete().
                boolean lastMember = walk.isAtItsEnd();
                upstreamCalls.decrementAndGet();
                context(NOTHING_IGNORED).moveOn(streamAttempt, providerFailure.errorCode(), Optional.empty(), false,
                        Optional.of(new NoCredentials(member, UpstreamFailure.from(providerFailure), attemptNumber)));
                streamAttempt.abandon();
                if (lastMember) {
                    settle(member, null, attemptNumber, Set.of());
                    return Flux.error(providerFailure);
                }
                return Flux.defer(() -> nextStep());
            }
            walk.called(member);
            if (!FailureClassifier.failsOver(providerFailure)) {
                // Not the provider's fault: counts as a breaker success,
                // as a terminal ProviderError does in complete().
                streamAttempt.ended(AttemptOutcome.failed(providerFailure.errorCode()));
                if (FailureClassifier.saysNothingAboutTheProvidersHealth(providerFailure)) {
                    streamAttempt.leaveTheBreakerAsItWas();
                } else {
                    streamAttempt.succeed();
                }
                settle(member, null, attemptNumber, Set.of());
                return Flux.error(withoutAWait(providerFailure));
            }
            if (FailureClassifier.saysNothingAboutTheProvidersHealth(providerFailure)) {
                streamAttempt.leaveTheBreakerAsItWas();
            } else {
                streamAttempt.fail(providerFailure);
            }
            lastCallTimedOut.set(AttemptLimit.ERROR_CODE.equals(providerFailure.errorCode())
                    ? new ProviderResponse.ProviderError(providerFailure.errorCode(), providerFailure.getMessage(), providerFailure.httpStatus(), true)
                    : null);
            waits.failed(member, UpstreamFailure.from(providerFailure).asProviderError());
            leaveAlone.askedToWait(member, providerFailure.retryAfter());
            Optional<Duration> wait = walk.waitBeforeAnotherTry(retries, member, attemptNumber,
                    FailureClassifier.retriesOnTheSameProvider(providerFailure), providerFailure.retryAfter(), budget,
                    new Door(breaker, openCircuits, bulkheadRegistry.bulkhead(member.provider())));
            if (wait.isEmpty()) {
                context(NOTHING_IGNORED).moveOn(streamAttempt, providerFailure.errorCode(), providerFailure.retryAfter(),
                        budget.isExhausted(), Optional.empty());
                if (breaker.getState() == CircuitBreaker.State.OPEN) {
                    breakerJustOpened(member);
                }
                return Flux.defer(() -> nextStep());
            }
            streamAttempt.ended(AttemptOutcome.failedOver(providerFailure.errorCode()).withRetryAfter(providerFailure.retryAfter()));
            publish(member);
            return calls.waitedBeforeARetry(wait.get())
                    .thenMany(Flux.defer(() ->
                            attempt(member, adapter, breaker, parameters.nowThatItWasCalled(ignored, adapter, member, request),
                                    attemptNumber + 1)));
        }

        /** Goes on as if the chain had been resolved knowing that this request may not be sent to this provider. Nothing was sent. */
        private Flux<ProviderResponse.StreamChunk> withoutTheProvider(ChainMember member, int failuresBefore, StreamAttempt streamAttempt) {
            upstreamCalls.decrementAndGet();
            streamAttempt.leaveTheBreakerAsItWas();
            AttemptContext context = context(NOTHING_IGNORED);
            ProviderResponse.ProviderError refusal = context.notEligible(request, members, member, failuresBefore, parameters).orElse(null);
            if (refusal == null) {
                streamAttempt.ended(context.movedOn(AttemptOutcome.WOULD_IGNORE_PARAMETER, budget.isExhausted()));
                return context.answerOfTheLastOne().map(this::endedWithoutCredentials).orElseGet(() -> Flux.defer(this::nextStep));
            }
            streamAttempt.ended(AttemptOutcome.failed(AttemptOutcome.WOULD_IGNORE_PARAMETER));
            attribution.set(new StreamAttribution(null, walk.membersTried(), refusal.failoverChain(), refusal.upstreamAttempts()));
            return Flux.error(new ProviderStreamException(refusal.httpStatus(), refusal.errorCode(), refusal.message(), false));
        }

        private Flux<ProviderResponse.StreamChunk> endedWithoutCredentials(NoCredentials last) {
            settle(last.member(), null, last.tries(), Set.of());
            return Flux.error(last.failure().asStreamException());
        }

        /** Reports a provider that could not be called, as {@link #complete} does. */
        private void turnedAway(ChainMember member, String reason, Ignored ignored) {
            AttemptContext context = context(ignored);
            context.moveOn(context.start(member), reason, budget.isExhausted());
        }

        /**
         * {@code member} is what the request is on now: being called, or waited for.
         *
         * @return false when the reader has given up, and {@code member} is not to be called
         */
        private boolean publish(ChainMember member) {
            StreamAttribution now = new StreamAttribution(null, walk.membersTried(), walk.providersTried(), upstreamCalls.get(),
                    Optional.of(EndedBy.of(member)));
            return soFar.updateAndGet(last -> last == null ? null : now) != null;
        }

        /** A reader that stops before anything was settled is still told what had been done for it. */
        private void givenUp() {
            endInDoubt.theRequestMovedOn();
            StreamAttribution last = soFar.getAndSet(null);
            if (last != null) {
                attribution.compareAndSet(null, last);
            }
        }

        private Flux<ProviderResponse.StreamChunk> cancelled(ChainMember member, int attemptNumber) {
            settle(member, null, attemptNumber, Set.of());
            ProviderResponse.ProviderError error = cancelledWhileCalling(member);
            return Flux.error(new ProviderStreamException(error.httpStatus(), error.errorCode(), error.message(), false));
        }

        private Flux<ProviderResponse.StreamChunk> allMembersFailed() {
            ProviderResponse.ProviderError error = limits.chainExhausted(request.model(), walk, walk.membersTried(), upstreamCalls.get(),
                    route, budget, Optional.ofNullable(lastCallTimedOut.get()), waits.shortest());
            attribution.set(new StreamAttribution(null, walk.membersTried(), error.failoverChain(), error.upstreamAttempts(), error.endedBy()));
            return Flux.error(new ProviderStreamException(error.httpStatus(), error.errorCode(), error.message(), false, error.retryAfter()));
        }

        /** {@code servedByProvider} is null when the stream ended with a failure of {@code endedBy} before its first chunk. */
        private void settle(ChainMember endedBy, String servedByProvider, int triesOnThisProvider, Set<RequestParameter> ignored) {
            attribution.set(new StreamAttribution(servedByProvider, triesOnThisProvider, walk.providersTried(), upstreamCalls.get(),
                    servedByProvider == null ? null : endedBy.model(), Optional.empty(), false, ignored, Optional.of(EndedBy.of(endedBy))));
        }
    }

    /**
     * The breaker permission and bulkhead slot held by one streaming
     * attempt. Each is given back exactly once, whichever of first chunk,
     * completion, failure or cancellation comes first.
     */
    private static final class StreamAttempt implements ProviderAttemptObserver.InFlightAttempt {
        private final CircuitBreaker breaker;
        private final Bulkhead bulkhead;
        private final ProviderAttemptObserver.InFlightAttempt inFlight;
        private final AtomicBoolean attemptEnded = new AtomicBoolean();
        private final LongSupplier nanoClock;
        private final long startNanos;
        private final Duration firstChunkLimit;
        private final AtomicBoolean cutAtItsLimit = new AtomicBoolean();
        private final AtomicBoolean chunkSeen = new AtomicBoolean();
        private final AtomicBoolean breakerSettled = new AtomicBoolean();
        private final AtomicBoolean bulkheadReleased = new AtomicBoolean();

        StreamAttempt(CircuitBreaker breaker, Bulkhead bulkhead, ProviderAttemptObserver.InFlightAttempt inFlight, LongSupplier nanoClock,
                      Duration firstChunkLimit) {
            this.firstChunkLimit = firstChunkLimit;
            this.breaker = breaker;
            this.bulkhead = bulkhead;
            this.inFlight = inFlight;
            this.nanoClock = nanoClock;
            this.startNanos = nanoClock.getAsLong();
        }

        @Override
        public void ended(AttemptOutcome outcome) {
            if (attemptEnded.compareAndSet(false, true)) {
                inFlight.ended(outcome);
            }
        }

        @Override
        public void endedEarlier(AttemptOutcome outcome, Duration ago) {
            if (attemptEnded.compareAndSet(false, true)) {
                inFlight.endedEarlier(outcome, ago);
            }
        }

        boolean firstChunk() {
            return chunkSeen.compareAndSet(false, true);
        }

        boolean sawChunk() {
            return chunkSeen.get();
        }

        Duration elapsed() {
            return Duration.ofNanos(nanoClock.getAsLong() - startNanos);
        }

        long startNanos() {
            return startNanos;
        }

        ProviderStreamException cutBeforeItsFirstChunk(ProviderStreamException timeout) {
            cutAtItsLimit.set(true);
            return timeout;
        }

        /** An attempt cut at its limit costs the request that limit, however the clock it is judged on has moved. */
        Duration spentBeforeItsFirstChunk() {
            return cutAtItsLimit.get() ? firstChunkLimit : elapsed();
        }

        void succeed() {
            if (breakerSettled.compareAndSet(false, true)) {
                breaker.onSuccess(elapsed().toNanos(), TimeUnit.NANOSECONDS);
            }
        }

        void fail(Throwable failure) {
            if (breakerSettled.compareAndSet(false, true)) {
                breaker.onError(elapsed().toNanos(), TimeUnit.NANOSECONDS, failure);
            }
        }

        /**
         * The first chunk already told the breaker this provider was
         * answering, and that is not taken back: it is what lets a
         * half-open breaker close without waiting for a whole stream.
         * A stream the provider then loses is recorded as a failure of
         * its own, so a provider whose streams keep dying still trips
         * the breaker.
         */
        void failedAfterFirstChunk(Throwable failure) {
            breaker.onError(elapsed().toNanos(), TimeUnit.NANOSECONDS, failure);
        }

        void leaveTheBreakerAsItWas() {
            if (breakerSettled.compareAndSet(false, true)) {
                breaker.releasePermission();
            }
        }

        void abandon() {
            leaveTheBreakerAsItWas();
            releaseBulkhead();
        }

        void releaseBulkhead() {
            if (bulkheadReleased.compareAndSet(false, true)) {
                bulkhead.onComplete();
            }
        }
    }

    private CircuitBreaker breakerFor(ChainMember member) {
        String key = member.provider() + ":" + member.model();
        CircuitBreaker breaker = breakerRegistry.circuitBreaker(key);
        // ADR-004: fast-open on another replica's hint, never fast-close,
        // and ONLY before this breaker has any local call history of its
        // own. A hint's TTL (30s) legitimately outlives a much shorter
        // local waitDurationInOpenState, so consulting it unconditionally
        // on every call would re-force a breaker back OPEN moments after
        // it locally recovers via its own half-open probes, fighting
        // fresher local evidence with a stale cross-replica observation.
        // Restricting the hint to "no local history yet" matches its real
        // purpose: letting a freshly-started replica fast-open before it
        // has gathered any data of its own, never overriding data it has.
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

    private void breakerJustOpened(ChainMember member) {
        if (breakerHintGateway != null) {
            breakerHintGateway.publishOpen(member.provider(), member.model());
        }
    }

    private ProviderResponse.ProviderError unknownRoute(String model) {
        return new ProviderResponse.ProviderError(
                "unknown_route", "No route configured for model " + model, 400, false, UNKNOWN_ROUTE_ATTEMPT_COUNT, List.of(), 0);
    }

    private Duration elapsedSince(long startNanos) {
        return Duration.ofNanos(nanoClock.getAsLong() - startNanos);
    }
}
