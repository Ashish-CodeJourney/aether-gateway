package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.Usage;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * One call through an {@link AetherTestGateway}: which providers the
 * router tried, which one served it, and what it used.
 *
 * <ul>
 *   <li>{@code number}: position in the gateway's log, starting at 1, in the order calls finished.</li>
 *   <li>{@code attempts}: what the router reported, in order, providers it passed over included.</li>
 *   <li>{@code model}: the model or route alias the caller asked for.</li>
 *   <li>{@code servedBy}: the provider whose answer was returned. A stream that broke part-way still names the provider it was on.</li>
 *   <li>{@code errorCode}: empty when the call succeeded.</li>
 *   <li>{@code usage}: the tokens the serving provider reported; all zero when the call failed.</li>
 *   <li>{@code duration}: time that passed on the virtual clock, so only simulated latency counts.</li>
 *   <li>{@code estimatedCostUsd}: present when the gateway has a price for the serving provider and upstream model.</li>
 * </ul>
 */
public record GatewayCall(int number, Operation operation, String model, List<Attempt> attempts, Optional<String> servedBy,
                          Optional<String> errorCode, Usage usage, Duration duration, Optional<BigDecimal> estimatedCostUsd) {

    public GatewayCall {
        attempts = List.copyOf(attempts);
    }

    public boolean succeeded() {
        return errorCode.isEmpty();
    }

    /**
     * The calls that reached a provider, retries and failovers included:
     * the number the answer's {@code upstreamAttempts} states and the
     * gateway sends as {@code X-Aether-Attempts}.
     */
    public int upstreamAttempts() {
        return (int) attempts.stream().filter(Attempt::reachedAProvider).count();
    }

    /**
     * The providers that were tried, in order, as the answer's
     * {@code failoverChain} and the {@code X-Aether-Failover-Chain} header
     * list them: a retry does not repeat the name, coming back after a
     * wait does, and a provider passed over because it had asked an
     * earlier request to wait is left out.
     */
    public List<String> failoverChain() {
        List<Attempt> tried = attempts.stream()
                .filter(attempt -> attempt.errorType().filter(AttemptOutcome.WAITING_RETRY_AFTER::equals).isEmpty())
                .toList();
        return IntStream.range(0, tried.size())
                .filter(index -> index == 0 || !tried.get(index).provider().equals(tried.get(index - 1).provider())
                        || !tried.get(index).model().equals(tried.get(index - 1).model()))
                .mapToObj(index -> tried.get(index).provider())
                .toList();
    }

    /**
     * The upstream model {@link #servedBy} was called with, which prices are
     * listed by; {@link #model} is the model or alias the caller asked for.
     * Empty when no provider served the call.
     */
    public Optional<String> servedModel() {
        return servedBy.flatMap(provider -> attempts.stream()
                .filter(attempt -> attempt.provider().equals(provider) && attempt.reachedAProvider())
                .map(Attempt::model)
                .reduce((first, later) -> later));
    }

    /** The provider of every attempt, in order, repeats included. */
    public List<String> attemptedProviders() {
        return attempts.stream().map(Attempt::provider).toList();
    }
}
