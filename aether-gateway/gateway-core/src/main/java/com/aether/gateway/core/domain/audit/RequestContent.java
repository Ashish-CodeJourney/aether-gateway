package com.aether.gateway.core.domain.audit;

public record RequestContent(String prompt, String response) {

    public static final RequestContent NONE = new RequestContent(null, null);
}
