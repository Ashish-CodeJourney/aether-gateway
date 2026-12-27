package com.aether.gateway.springai;

/**
 * Whether the model may, must or must not call a tool. Sent as OpenAI's
 * {@code tool_choice}, which each provider adapter translates to its own
 * form or refuses when its provider has no equivalent.
 */
public record AetherToolChoice(Mode mode, String functionName) {

    public enum Mode { AUTO, NONE, REQUIRED, FUNCTION }

    /** The model decides. This is also what a provider does when no choice is sent. */
    public static final AetherToolChoice AUTO = new AetherToolChoice(Mode.AUTO, null);

    /** The model must answer in text. */
    public static final AetherToolChoice NONE = new AetherToolChoice(Mode.NONE, null);

    /** The model must call at least one tool. */
    public static final AetherToolChoice REQUIRED = new AetherToolChoice(Mode.REQUIRED, null);

    public AetherToolChoice {
        if (mode == null) {
            throw new IllegalArgumentException("tool choice mode must not be null");
        }
        if ((mode == Mode.FUNCTION) != (functionName != null && !functionName.isBlank())) {
            throw new IllegalArgumentException("a tool choice names a function exactly when its mode is FUNCTION");
        }
    }

    /** The model must call this tool. */
    public static AetherToolChoice function(String functionName) {
        return new AetherToolChoice(Mode.FUNCTION, functionName);
    }
}
