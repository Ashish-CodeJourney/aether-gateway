package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What one provider does with the optional parameters of a request, taken
 * from its public API documentation: which ones it, or the model asked
 * for, has no equivalent for, and where its range is narrower than that
 * of the chat completions API. {@link #fit} is what the adapter sends and
 * {@link #ignoredIn} what it reports; both follow from the same
 * declaration, so they cannot disagree. A value the caller wrote down is
 * sent even if it is the chat completions API's default, because the
 * model may have another, unless {@link #leavingOutDefaultsOf} says
 * otherwise; where it is not sent it is left out without a report, since
 * it asks for nothing there.
 *
 * <p>Every rule sees the values the caller sent. They are only mapped
 * into the provider's range once it is settled what is sent at all.
 */
public final class ParameterSupport {

    /** Nothing is sent anywhere, so every parameter is ignored. */
    public static final ParameterSupport NONE = ignoring(RequestParameter.values());

    private record Range(RequestParameter parameter, UnaryOperator<ChatCompletionRequest> mapping) {

        boolean changes(ChatCompletionRequest request) {
            return parameter.isAskedForBy(request) && !mapping.apply(request).equals(request);
        }
    }

    private final UnaryOperator<ChatCompletionRequest> withoutDefaults;
    private final Function<ChatCompletionRequest, Set<RequestParameter>> unsupported;
    private final List<Range> ranges;

    private ParameterSupport(
            UnaryOperator<ChatCompletionRequest> withoutDefaults, Function<ChatCompletionRequest, Set<RequestParameter>> unsupported,
            List<Range> ranges) {
        this.withoutDefaults = withoutDefaults;
        this.unsupported = unsupported;
        this.ranges = ranges;
    }

    /** Everything is sent as it is, except {@code parameters}. */
    public static ParameterSupport ignoring(RequestParameter... parameters) {
        Set<RequestParameter> ignored = Set.of(parameters);
        return new ParameterSupport(ParameterSupport::withoutParallelismOfNoTools, request -> ignored, List.of());
    }

    /** Also ignores what {@code rule} names for a request. */
    public ParameterSupport alsoIgnoring(Function<ChatCompletionRequest, Set<RequestParameter>> rule) {
        return new ParameterSupport(withoutDefaults, request -> {
            Set<RequestParameter> all = EnumSet.noneOf(RequestParameter.class);
            all.addAll(unsupported.apply(request));
            all.addAll(rule.apply(request));
            return all;
        }, ranges);
    }

    /**
     * Sends {@code parameters} only to the models {@link DocumentedParameters}
     * has for {@code type}. For parameters the gateway did not always
     * send: any other name, known or not, goes on getting what it got,
     * because one the model rejects fails the whole request.
     */
    public ParameterSupport sendingOnlyWhereDocumented(String type, RequestParameter... parameters) {
        Set<RequestParameter> limited = Set.of(parameters);
        return alsoIgnoring(request -> {
            Set<RequestParameter> taken = DocumentedParameters.takenBy(type, request.model());
            return limited.stream().filter(parameter -> !taken.contains(parameter)).collect(Collectors.toUnmodifiableSet());
        });
    }

    /**
     * Never sends {@code parameters} to {@code models}, whose provider
     * documents that they reject or disregard them. A name that only
     * resembles one of them has to be left alone.
     */
    public ParameterSupport neverSendingTo(Pattern models, RequestParameter... parameters) {
        Set<RequestParameter> rejected = Set.of(parameters);
        return alsoIgnoring(request -> models.matcher(request.model()).matches() ? rejected : Set.of());
    }

    /** Also leaves out, without a report, a value that says what the model does anyway. */
    public ParameterSupport alsoDroppingDefaults(UnaryOperator<ChatCompletionRequest> removal) {
        return new ParameterSupport(request -> removal.apply(withoutDefaults.apply(request)), unsupported, ranges);
    }

    /**
     * Also leaves out, without a report, a value of {@code parameters}
     * that is the chat completions API's default. Some SDKs write
     * {@code parallel_tool_calls: true} on every request with tools, and
     * a server nothing is known about may reject the field.
     */
    public ParameterSupport leavingOutDefaultsOf(RequestParameter... parameters) {
        List<RequestParameter> all = List.of(parameters);
        return alsoDroppingDefaults(request -> without(
                all.stream().filter(parameter -> !parameter.isAskedForBy(request)).collect(Collectors.toUnmodifiableSet()), request));
    }

    /**
     * Also maps values of {@code parameter} into the provider's range. A
     * strict request asks for its values as they are, so for one a value
     * that would be changed counts as ignored.
     */
    public ParameterSupport alsoMapping(RequestParameter parameter, UnaryOperator<ChatCompletionRequest> mapping) {
        return new ParameterSupport(withoutDefaults, unsupported,
                Stream.concat(ranges.stream(), Stream.of(new Range(parameter, mapping))).toList());
    }

    public ParameterSupport withTemperatureAtMost(double maximum) {
        return alsoMapping(RequestParameter.TEMPERATURE, request -> request.temperature() != null && request.temperature() > maximum
                ? request.withTemperature(maximum) : request);
    }

    public ParameterSupport withPenaltiesAtMost(double maximum) {
        return alsoMapping(RequestParameter.FREQUENCY_PENALTY, options(o -> isAbove(maximum, o.frequencyPenalty()) ? o.withFrequencyPenalty(maximum) : o))
                .alsoMapping(RequestParameter.PRESENCE_PENALTY, options(o -> isAbove(maximum, o.presencePenalty()) ? o.withPresencePenalty(maximum) : o));
    }

    /** The request as this provider can take it: values in its range, and nothing it does not support. */
    public ChatCompletionRequest fit(ChatCompletionRequest request) {
        ChatCompletionRequest asked = withoutDefaults.apply(request);
        ChatCompletionRequest supported = without(unsupported.apply(asked), asked);
        ChatCompletionRequest inRange = ranges.stream()
                .reduce(supported, (current, range) -> range.mapping().apply(current), (first, second) -> second);
        return inRange.withOptions(inRange.options().withStrict(false));
    }

    /**
     * The parameters the request asks for that {@link #fit} leaves out
     * and, when the request is strict, those whose value it would change.
     */
    public Set<RequestParameter> ignoredIn(ChatCompletionRequest request) {
        ChatCompletionRequest asked = withoutDefaults.apply(request);
        Set<RequestParameter> notSupported = unsupported.apply(asked);
        Stream<RequestParameter> leftOut = notSupported.stream().filter(parameter -> parameter.isAskedForBy(asked));
        Stream<RequestParameter> changed = request.options().strict()
                ? ranges.stream().filter(range -> range.changes(asked)).map(Range::parameter)
                : Stream.empty();
        return Stream.concat(leftOut, changed).collect(Collectors.toUnmodifiableSet());
    }

    /** OpenAI rejects {@code parallel_tool_calls} on a request that offers no tools. */
    private static ChatCompletionRequest withoutParallelismOfNoTools(ChatCompletionRequest request) {
        return request.tools().isEmpty() ? RequestParameter.PARALLEL_TOOL_CALLS.removeFrom(request) : request;
    }

    private static ChatCompletionRequest without(Set<RequestParameter> parameters, ChatCompletionRequest request) {
        return parameters.stream().reduce(request, (current, parameter) -> parameter.removeFrom(current), (first, second) -> second);
    }

    /** A mapping of a request's options. */
    public static UnaryOperator<ChatCompletionRequest> options(UnaryOperator<GenerationOptions> mapping) {
        return request -> request.withOptions(mapping.apply(request.options()));
    }

    private static boolean isAbove(double maximum, Double value) {
        return value != null && value > maximum;
    }
}
