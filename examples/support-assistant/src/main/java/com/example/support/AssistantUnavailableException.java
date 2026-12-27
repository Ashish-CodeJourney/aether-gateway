package com.example.support;

/** Every provider in the chain failed, or the conversation could not be finished. */
public class AssistantUnavailableException extends RuntimeException {

    private final String code;

    AssistantUnavailableException(String code, String message) {
        super(message);
        this.code = code;
    }

    static AssistantUnavailableException toolLoop(int maxToolRounds) {
        return new AssistantUnavailableException(
                "tool_loop_limit", "The model was still asking for tools after " + maxToolRounds + " rounds");
    }

    public String code() {
        return code;
    }
}
