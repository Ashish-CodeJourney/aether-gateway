package com.aether.gateway.core.domain;

/** The X-Aether-Prompt header referenced a prompt/alias/version that does not exist. */
public class PromptNotFoundException extends RuntimeException {

    public PromptNotFoundException(String reference) {
        super("Prompt reference not found: " + reference);
    }
}
