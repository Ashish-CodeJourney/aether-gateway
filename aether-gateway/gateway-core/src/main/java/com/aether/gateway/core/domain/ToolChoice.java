package com.aether.gateway.core.domain;

/**
 * Whether the model may, must or must not call one of the tools a request
 * offers.
 *
 * @param json the {@code tool_choice} value of the chat completions API, as JSON text
 */
public record ToolChoice(String json) {

    /** The model decides. This is what a provider does when nothing is said. */
    public static final ToolChoice AUTO = mode("auto");

    /** The model answers in text and calls no tool. */
    public static final ToolChoice NONE = mode("none");

    /** The model calls at least one tool. */
    public static final ToolChoice REQUIRED = mode("required");

    public ToolChoice {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("A tool choice must not be blank");
        }
    }

    /** The model calls this tool. */
    public static ToolChoice function(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("A tool choice that names a tool needs its name");
        }
        return new ToolChoice("{\"type\":\"function\",\"function\":{\"name\":" + JsonText.quoted(name) + "}}");
    }

    private static ToolChoice mode(String name) {
        return new ToolChoice(JsonText.quoted(name));
    }
}
