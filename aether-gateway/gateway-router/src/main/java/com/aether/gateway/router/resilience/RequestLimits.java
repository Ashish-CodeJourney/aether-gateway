package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TimeoutBudget;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.router.routing.RoutingSource;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * The limits that hold for a request, shared by the chat,
 * streaming and embeddings routers. A route's {@code timeouts:} win over
 * its provider's, and a provider's over the global ones.
 */
record RequestLimits(UpstreamTimeouts global, Duration requestBudget, RoutingSource routing) {

    /** The time the request has across every attempt: the route's {@code timeouts.request}, or the global one. */
    Duration requestBudgetOf(RouteConfig route) {
        return route.timeouts().get(UpstreamLimit.REQUEST).orElse(requestBudget);
    }

    UpstreamTimeouts of(RouteConfig route, ChainMember member) {
        return global.with(routing.timeoutsFor(member.provider())).with(route.timeouts());
    }

    /**
     * What the caller is told when no provider on the chain served the
     * request. It is {@code 504 provider_timeout} when the request ran
     * out of time or the last provider called did not answer in time,
     * and {@code 502 no_healthy_provider} for every other way a chain
     * runs out, which is the one that passes on {@code retryAfter}: how
     * long the providers asked to be left alone.
     */
    ProviderResponse.ProviderError chainExhausted(String model, ChainWalk walk, int attemptCount, int upstreamAttempts,
                                                  RouteConfig route, TimeoutBudget budget,
                                                  Optional<ProviderResponse.ProviderError> lastCallTimedOut,
                                                  Optional<Duration> retryAfter) {
        List<String> attempted = walk.providersTried();
        if (lastCallTimedOut.isPresent()) {
            return new ProviderResponse.ProviderError(AttemptLimit.ERROR_CODE,
                    lastCallTimedOut.get().message() + "; no provider answered for model " + model + " (attempted: " + attempted + ")",
                    504, false, attemptCount, attempted, upstreamAttempts).withEndedBy(walk.calledLast());
        }
        if (budget.isExhausted()) {
            return new ProviderResponse.ProviderError(AttemptLimit.ERROR_CODE,
                    "The request for model " + model + " ran out of time: its " + AttemptLimit.text(requestBudgetOf(route))
                            + " were used up before a provider answered (timeouts.request) (attempted: " + attempted + ")",
                    504, false, attemptCount, attempted, upstreamAttempts).withEndedBy(walk.calledLast());
        }
        return new ProviderResponse.ProviderError("no_healthy_provider",
                "All providers unavailable for model " + model + " (attempted: " + attempted + ")",
                502, false, attemptCount, attempted, upstreamAttempts)
                .withRetryAfter(retryAfter)
                .withEndedBy(walk.calledLast());
    }

    static Optional<ProviderResponse.ProviderError> timeoutIn(ProviderResponse.ProviderError failure) {
        return AttemptLimit.ERROR_CODE.equals(failure.errorCode()) ? Optional.of(failure) : Optional.empty();
    }
}
