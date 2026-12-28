package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.RequestParameter;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * What one provider does with the optional parameters of a request, taken
 * from its public API documentation: which ones it, or the model asked
 * for, has no equivalent for, and where its range is narrower than that
 * of the chat completions API. {@link #fit} is what the adapter sends and
 * {@link #ignoredIn} what it reports; both follow from the same
 * declaration, so they cannot disagree.
 */
public final class ParameterSupport {

    /** Nothing is sent anywhere, so every parameter is ignored. */
    public static final ParameterSupport NONE = ignoring(RequestParameter.values());

    private final UnaryOperator<ChatCompletionRequest> ranges;
    private final Function<ChatCompletionRequest, Set<RequestParameter>> unsupported;

    private ParameterSupport(UnaryOperator<ChatCompletionRequest> ranges, Function<ChatCompletionRequest, Set<RequestParameter>> unsupported) {
        this.ranges = ranges;
        this.unsupported = unsupported;
    }

    /** Everything is sent as it is, except {@code parameters}. */
    public static ParameterSupport ignoring(RequestParameter... parameters) {
        Set<RequestParameter> ignored = Set.of(parameters);
        return new ParameterSupport(request -> request, request -> ignored);
    }

    /** Also ignores what {@code rule} names for a request, whose values are already in the provider's range. */
    public ParameterSupport alsoIgnoring(Function<ChatCompletionRequest, Set<RequestParameter>> rule) {
        return new ParameterSupport(ranges, request -> {
            Set<RequestParameter> all = EnumSet.noneOf(RequestParameter.class);
            all.addAll(unsupported.apply(request));
            all.addAll(rule.apply(request));
            return all;
        });
    }

    /** Also maps values into the provider's range, or removes one that says what the provider does anyway. */
    public ParameterSupport alsoMapping(UnaryOperator<ChatCompletionRequest> mapping) {
        return new ParameterSupport(request -> mapping.apply(ranges.apply(request)), unsupported);
    }

    /** The request as this provider can take it: values in its range, and nothing it does not support. */
    public ChatCompletionRequest fit(ChatCompletionRequest request) {
        ChatCompletionRequest inRange = ranges.apply(request);
        ChatCompletionRequest supported = unsupported.apply(inRange).stream()
                .reduce(inRange, (current, parameter) -> parameter.removeFrom(current), (first, second) -> second);
        return supported.withOptions(supported.options().withStrict(false));
    }

    /** The parameters the request asks for that {@link #fit} leaves out. */
    public Set<RequestParameter> ignoredIn(ChatCompletionRequest request) {
        ChatCompletionRequest inRange = ranges.apply(request);
        Set<RequestParameter> notSupported = unsupported.apply(inRange);
        return Arrays.stream(RequestParameter.values())
                .filter(notSupported::contains)
                .filter(parameter -> parameter.isAskedForBy(inRange))
                .collect(Collectors.toUnmodifiableSet());
    }

    public static UnaryOperator<ChatCompletionRequest> temperatureAtMost(double maximum) {
        return request -> request.temperature() != null && request.temperature() > maximum ? request.withTemperature(maximum) : request;
    }

    public static UnaryOperator<ChatCompletionRequest> penaltiesAtMost(double maximum) {
        return request -> request.withOptions(request.options()
                .withFrequencyPenalty(atMost(maximum, request.options().frequencyPenalty()))
                .withPresencePenalty(atMost(maximum, request.options().presencePenalty())));
    }

    private static Double atMost(double maximum, Double value) {
        return value == null ? null : Double.valueOf(Math.min(maximum, value));
    }
}
