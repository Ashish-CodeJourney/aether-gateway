package com.aether.gateway.testkit.assertj;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Attempt;
import com.aether.gateway.testkit.GatewayCall;
import com.aether.gateway.testkit.ProviderInteraction;
import org.assertj.core.api.AbstractAssert;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Assertions on a call that went through an {@link AetherTestGateway}:
 * the most recent one, or the one chosen with {@link #forCall(int)}.
 * {@link #hasCallCount(int)} and {@link #madeNoExternalProviderCalls()}
 * look at everything the gateway has handled.
 */
public class AetherGatewayAssert extends AbstractAssert<AetherGatewayAssert, AetherTestGateway> {

    private final int callNumber;

    AetherGatewayAssert(AetherTestGateway gateway, int callNumber) {
        super(gateway, AetherGatewayAssert.class);
        this.callNumber = callNumber;
    }

    /** Looks at this call instead of the last one. Calls are numbered from 1 in the order they finished. */
    public AetherGatewayAssert forCall(int number) {
        isNotNull();
        int handled = actual.calls().size();
        if (number < 1 || number > handled) {
            fail("Expected the gateway to have handled call #" + number + ", but it has handled " + calls(handled) + ".");
        }
        return new AetherGatewayAssert(actual, number);
    }

    /** The gateway has handled exactly this many calls. */
    public AetherGatewayAssert hasCallCount(int expected) {
        isNotNull();
        int handled = actual.calls().size();
        if (handled != expected) {
            fail("Expected the gateway to have handled " + calls(expected) + ", but it has handled " + calls(handled) + ".");
        }
        return this;
    }

    /** The call ended with a completion, a complete stream or embeddings. */
    public AetherGatewayAssert succeeded() {
        GatewayCall call = call();
        call.errorCode().ifPresent(error -> fail("Expected " + name(call) + " to succeed, but it failed with " + error + ".", call));
        return this;
    }

    /** The call ended in this error code, for example {@code no_healthy_provider} or {@code budget_exceeded}. */
    public AetherGatewayAssert failedWith(String errorCode) {
        GatewayCall call = call();
        if (call.errorCode().isEmpty()) {
            fail("Expected " + name(call) + " to fail with " + errorCode + ", but it succeeded.", call);
        }
        if (!call.errorCode().get().equals(errorCode)) {
            fail("Expected " + name(call) + " to fail with " + errorCode + ", but it failed with " + call.errorCode().get() + ".", call);
        }
        return this;
    }

    /** The answer that was returned came from this provider. */
    public AetherGatewayAssert usedProvider(String provider) {
        GatewayCall call = call();
        String expectation = "Expected " + name(call) + " to be served by provider " + quoted(provider);
        if (call.servedBy().isEmpty()) {
            fail(expectation + ", but no provider served it: it failed with " + call.errorCode().orElse("no error code") + ".", call);
        }
        if (!call.servedBy().get().equals(provider)) {
            fail(expectation + ", but it was served by " + quoted(call.servedBy().get()) + ".", call);
        }
        return this;
    }

    /**
     * The router turned to exactly these providers, one entry per attempt,
     * in this order, whether or not it then called them: a retry repeats
     * the provider's name, and a provider that was passed over, for an open
     * circuit say, is listed although nothing was sent to it. It is the
     * same for a streamed call. {@link GatewayCall#upstreamAttempts()}
     * counts only the calls that were made.
     */
    public AetherGatewayAssert attempted(String... providersInOrder) {
        GatewayCall call = call();
        List<String> expected = List.of(providersInOrder);
        if (!call.attemptedProviders().equals(expected)) {
            fail("Expected " + name(call) + " to attempt providers " + expected + " in that order, but it attempted "
                    + call.attemptedProviders() + ".", call);
        }
        return this;
    }

    /**
     * Nothing was sent to any provider, as when a quota rejects the call
     * first or every circuit on the route is open: the call's
     * {@link GatewayCall#upstreamAttempts()} is zero, though providers may
     * have been passed over.
     */
    public AetherGatewayAssert madeNoProviderCalls() {
        GatewayCall call = call();
        if (call.upstreamAttempts() != 0) {
            fail("Expected " + name(call) + " to reach no provider, but it attempted " + call.attemptedProviders() + ".", call);
        }
        return this;
    }

    /**
     * An attempt on this provider failed, or it was passed over, and the
     * router moved on to a different provider. Retrying the same provider
     * is not a failover. Continue with {@link FailedOver#to(String)} to name
     * the provider it moved to.
     *
     * <p>This says that the router moved on, not who answered or that any
     * call was made: with every circuit open it passes although nothing
     * was sent. Add {@link #usedProvider(String)} to say who answered, and
     * check {@link GatewayCall#upstreamAttempts()} or
     * {@link AetherTestGateway#providerInteractions()} to say that a provider was really
     * called.
     */
    public FailedOver failedOverFrom(String provider) {
        GatewayCall call = call();
        List<String> next = movedOnTo(call, provider);
        if (next.isEmpty()) {
            fail("Expected " + name(call) + " to fail over from provider " + quoted(provider) + ", but it did not.", call);
        }
        return new FailedOver(actual, callNumber, provider, next);
    }

    /** The router did not call this provider because its circuit breaker was open. */
    public AetherGatewayAssert skippedOpenCircuit(String provider) {
        GatewayCall call = call();
        boolean skipped = call.attempts().stream()
                .anyMatch(attempt -> attempt.provider().equals(provider) && attempt.errorType().filter("circuit_open"::equals).isPresent());
        if (!skipped) {
            fail("Expected " + name(call) + " to skip provider " + quoted(provider) + " because its circuit was open, but it did not.", call);
        }
        return this;
    }

    /**
     * This provider asked the gateway to leave it alone for {@code wait}
     * when it failed this call or, if the call passed it over, had this
     * much left of the wait it asked an earlier one for.
     */
    public AetherGatewayAssert askedToWait(String provider, Duration wait) {
        GatewayCall call = call();
        List<Duration> asked = call.attempts().stream()
                .filter(attempt -> attempt.provider().equals(provider))
                .flatMap(attempt -> attempt.retryAfter().stream())
                .toList();
        if (!asked.contains(wait)) {
            fail("Expected provider " + quoted(provider) + " to ask " + name(call) + " to wait " + format(wait) + ", but it asked for "
                    + (asked.isEmpty() ? "no wait" : asked.stream().map(AetherGatewayAssert::format).distinct().collect(Collectors.joining(", ")))
                    + ".", call);
        }
        return this;
    }

    /**
     * Every provider adapter this gateway has invoked, in any call, was a
     * TestKit {@code MockLlm} or a cassette in replay. It fails if the
     * gateway was given another adapter, or a cassette that is recording,
     * and the router reached it. It cannot see network calls made
     * by code that does not go through this gateway.
     */
    public AetherGatewayAssert madeNoExternalProviderCalls() {
        isNotNull();
        List<ProviderInteraction> external = actual.providerInteractions().stream().filter(interaction -> !interaction.simulated()).toList();
        if (!external.isEmpty()) {
            fail("Expected every provider call to go to a TestKit MockLlm, but " + external.size()
                    + " reached an adapter that is not one:\n"
                    + external.stream().map(AetherGatewayAssert::describe).collect(Collectors.joining("\n")));
        }
        return this;
    }

    /** The call succeeded and took no longer than this on the gateway's virtual clock, where only simulated latency passes. */
    public AetherGatewayAssert completedWithin(Duration limit) {
        GatewayCall call = call();
        String expectation = "Expected " + name(call) + " to complete within " + format(limit) + " on the virtual clock";
        call.errorCode().ifPresent(error -> fail(expectation + ", but it failed with " + error + ".", call));
        if (call.duration().compareTo(limit) > 0) {
            fail(expectation + ", but it took " + format(call.duration()) + ".");
        }
        return this;
    }

    /** The serving provider reported exactly these prompt and completion tokens. */
    public AetherGatewayAssert tokenUsage(int promptTokens, int completionTokens) {
        GatewayCall call = call();
        if (call.usage().promptTokens() != promptTokens || call.usage().completionTokens() != completionTokens) {
            fail("Expected " + name(call) + " to use " + promptTokens + " prompt and " + completionTokens + " completion tokens, but it used "
                    + call.usage().promptTokens() + " prompt and " + call.usage().completionTokens() + " completion tokens.");
        }
        return this;
    }

    /** The serving provider reported exactly this many tokens in total. */
    public AetherGatewayAssert totalTokens(int expected) {
        GatewayCall call = call();
        if (call.usage().totalTokens() != expected) {
            fail("Expected " + name(call) + " to use " + expected + " tokens in total, but it used " + call.usage().totalTokens() + ".");
        }
        return this;
    }

    /** The serving provider reported no more than this many tokens in total. */
    public AetherGatewayAssert totalTokensAtMost(int limit) {
        GatewayCall call = call();
        if (call.usage().totalTokens() > limit) {
            fail("Expected " + name(call) + " to use at most " + limit + " tokens in total, but it used " + call.usage().totalTokens() + ".");
        }
        return this;
    }

    /** The call's estimated cost in USD is no more than this. Needs a price for the serving provider and model. */
    public AetherGatewayAssert estimatedCostAtMost(String usd) {
        GatewayCall call = call();
        BigDecimal limit = new BigDecimal(usd);
        String expectation = "Expected " + name(call) + " to cost at most $" + limit.toPlainString();
        if (call.estimatedCostUsd().isEmpty()) {
            fail(expectation + ", but it has no estimated cost: the gateway has no price for "
                    + call.servedBy().map(provider -> "provider " + quoted(provider)).orElse("a call no provider served")
                    + ". Add one with builder().price(...).");
        }
        if (call.estimatedCostUsd().get().compareTo(limit) > 0) {
            fail(expectation + ", but its estimated cost was $" + call.estimatedCostUsd().get().stripTrailingZeros().toPlainString() + ".");
        }
        return this;
    }

    /** The outcome of {@link #failedOverFrom(String)}, which can also say where the router went. */
    public static final class FailedOver extends AetherGatewayAssert {

        private final int callNumber;
        private final String from;
        private final List<String> movedTo;

        private FailedOver(AetherTestGateway gateway, int callNumber, String from, List<String> movedTo) {
            super(gateway, callNumber);
            this.callNumber = callNumber;
            this.from = from;
            this.movedTo = movedTo;
        }

        /**
         * After the failed provider the router moved to this one. That is
         * the provider it turned to next or, when that one was passed over,
         * the one it then called. It does not say that this provider
         * answered or was called: see {@link #usedProvider(String)}.
         */
        public AetherGatewayAssert to(String provider) {
            if (!movedTo.contains(provider)) {
                GatewayCall call = call();
                fail("Expected " + name(call) + " to fail over from provider " + quoted(from) + " to " + quoted(provider)
                        + ", but it failed over to " + movedTo.stream().map(AetherGatewayAssert::quoted).collect(Collectors.joining(", then "))
                        + ".", call);
            }
            return new AetherGatewayAssert(actual, callNumber);
        }
    }

    GatewayCall call() {
        isNotNull();
        List<GatewayCall> handled = actual.calls();
        if (handled.isEmpty()) {
            fail("Expected the gateway to have handled a call, but none has gone through it.");
        }
        return callNumber == 0 ? handled.getLast() : handled.get(callNumber - 1);
    }

    void fail(String message) {
        failWithMessage("%s", message);
    }

    void fail(String message, GatewayCall call) {
        fail(message + "\nAttempts:\n" + attemptsOf(call));
    }

    static String name(GatewayCall call) {
        return "call #" + call.number() + " (" + call.operation().name().toLowerCase() + " " + call.model() + ")";
    }

    static String quoted(String text) {
        return "\"" + text + "\"";
    }

    /**
     * Where the router went from the first attempt on {@code provider} that
     * it failed over from: the next other provider it turned to, followed,
     * if it did not call that one, by the next other provider it did call.
     */
    private static List<String> movedOnTo(GatewayCall call, String provider) {
        List<Attempt> attempts = call.attempts();
        return IntStream.range(0, attempts.size())
                .filter(index -> attempts.get(index).provider().equals(provider) && attempts.get(index).outcome() == Attempt.Outcome.FAILED_OVER)
                .mapToObj(index -> attempts.subList(index + 1, attempts.size()).stream()
                        .filter(next -> !next.provider().equals(provider))
                        .toList())
                .filter(later -> !later.isEmpty())
                .map(later -> Stream.concat(Stream.of(later.getFirst()), later.stream().filter(Attempt::reachedAProvider).limit(1))
                        .map(Attempt::provider)
                        .distinct()
                        .toList())
                .findFirst()
                .orElse(List.of());
    }

    private static String attemptsOf(GatewayCall call) {
        if (call.attempts().isEmpty()) {
            return "  (no provider was attempted)";
        }
        return IntStream.range(0, call.attempts().size())
                .mapToObj(index -> "  " + (index + 1) + ". " + describe(call.attempts().get(index)))
                .collect(Collectors.joining("\n"));
    }

    private static String describe(Attempt attempt) {
        String result = switch (attempt.outcome()) {
            case SERVED -> "served";
            case FAILED_OVER -> "failed over";
            case FAILED -> "failed";
        };
        return attempt.provider() + "/" + attempt.model() + " -> " + result + attempt.errorType()
                .map(type -> " (" + type + attempt.retryAfter().map(wait -> ", retry after " + format(wait)).orElse("") + ")")
                .orElse("");
    }

    private static String describe(ProviderInteraction interaction) {
        return switch (interaction) {
            case ProviderInteraction.Chat chat -> "  chat to " + quoted(chat.provider()) + " (model " + chat.request().model() + ")";
            case ProviderInteraction.Stream stream -> "  stream to " + quoted(stream.provider()) + " (model " + stream.request().model() + ")";
            case ProviderInteraction.Embedding embedding ->
                    "  embedding to " + quoted(embedding.provider()) + " (model " + embedding.request().model() + ")";
        };
    }

    private static String calls(int count) {
        return count + (count == 1 ? " call" : " calls");
    }

    private static String format(Duration duration) {
        long millis = duration.toMillis();
        return millis % 1000 == 0 ? (millis / 1000) + "s" : millis + "ms";
    }
}
