package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.GenerationOptions;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * A chat request with the values it was asked with that the gateway's
 * own request type refuses, such as a {@code maxTokens} of -1 for "no
 * limit". A model that is called without the gateway may accept them, and
 * a recording keeps them as they are.
 */
record AskedRequest(ChatCompletionRequest request, Map<String, Number> uncheckedOptions) {

    private static final Map<String, BiFunction<GenerationOptions, Number, GenerationOptions>> OPTIONS = Map.of(
            "maxTokens", (options, value) -> options.withMaxTokens(value.intValue()),
            "topP", (options, value) -> options.withTopP(value.doubleValue()),
            "topK", (options, value) -> options.withTopK(value.intValue()),
            "frequencyPenalty", (options, value) -> options.withFrequencyPenalty(value.doubleValue()),
            "presencePenalty", (options, value) -> options.withPresencePenalty(value.doubleValue()));

    AskedRequest {
        uncheckedOptions = Map.copyOf(uncheckedOptions);
    }

    static AskedRequest of(ChatCompletionRequest request) {
        return new AskedRequest(request, Map.of());
    }

    static AskedRequest of(ChatCompletionRequest request, Map<String, Number> asGiven) {
        List<String> unknown = asGiven.keySet().stream().filter(name -> !OPTIONS.containsKey(name)).sorted().toList();
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("Cannot record " + String.join(", ", unknown) + " as an option; the options are "
                    + String.join(", ", OPTIONS.keySet().stream().sorted().toList()) + ".");
        }
        Map<String, Number> unchecked = new LinkedHashMap<>();
        GenerationOptions options = request.options();
        for (Map.Entry<String, Number> option : asGiven.entrySet()) {
            if (fits(option.getKey(), option.getValue())) {
                options = OPTIONS.get(option.getKey()).apply(options, option.getValue());
            } else {
                unchecked.put(option.getKey(), option.getValue());
            }
        }
        return new AskedRequest(request.withOptions(options), unchecked);
    }

    /** Whether the gateway's request type takes this value. */
    static boolean fits(String option, Number value) {
        try {
            OPTIONS.get(option).apply(GenerationOptions.NONE, value);
            return true;
        } catch (IllegalArgumentException refused) {
            return false;
        }
    }
}
