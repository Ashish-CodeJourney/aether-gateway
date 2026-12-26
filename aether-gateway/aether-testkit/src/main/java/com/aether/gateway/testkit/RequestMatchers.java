package com.aether.gateway.testkit;

/** Entry points for describing which requests a {@link MockLlm} rule answers. */
public final class RequestMatchers {

    private static final RequestMatcher ANY = new RequestMatcher() {
        @Override
        public boolean matches(com.aether.gateway.core.domain.ChatCompletionRequest request) {
            return true;
        }

        @Override
        public String describe() {
            return "any request arrives";
        }
    };

    private RequestMatchers() {
    }

    /** Matches every request. Use it for a catch-all rule, scripted last. */
    public static RequestMatcher anyRequest() {
        return ANY;
    }

    /** Starts a request description; add conditions, all of which must hold. */
    public static RequestSpec request() {
        return RequestSpec.EMPTY;
    }
}
