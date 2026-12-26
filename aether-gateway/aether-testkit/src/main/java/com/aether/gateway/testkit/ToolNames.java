package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Function names of the tools a request offers. The gateway carries each
 * tool definition as opaque OpenAI-format JSON, so the name is read with
 * a pattern instead of a JSON parser: the first {@code "name"} property
 * of each definition.
 */
final class ToolNames {

    private static final Pattern NAME = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"");

    private ToolNames() {
    }

    static List<String> of(ChatCompletionRequest request) {
        return request.tools().stream()
                .map(NAME::matcher)
                .filter(Matcher::find)
                .map(matcher -> matcher.group(1))
                .toList();
    }
}
