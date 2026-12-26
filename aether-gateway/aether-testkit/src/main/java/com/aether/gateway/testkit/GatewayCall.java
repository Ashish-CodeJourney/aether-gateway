package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.Usage;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * One call through an {@link AetherTestGateway}: which providers the
 * router tried, which one served it, and what it used.
 *
 * <ul>
 *   <li>{@code number}: position in the gateway's log, starting at 1, in the order calls finished.</li>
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

    /** The provider of every attempt, in order, repeats included. */
    public List<String> attemptedProviders() {
        return attempts.stream().map(Attempt::provider).toList();
    }

    String describe() {
        return "call #" + number + " (" + operation.name().toLowerCase() + " " + model + ")";
    }

    String describeAttempts() {
        if (attempts.isEmpty()) {
            return "  (no provider was attempted)";
        }
        return IntStream.range(0, attempts.size())
                .mapToObj(index -> "  " + (index + 1) + ". " + attempts.get(index).describe())
                .collect(Collectors.joining("\n"));
    }
}
