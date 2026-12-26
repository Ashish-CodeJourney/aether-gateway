package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;

import java.util.function.Function;

/**
 * What a {@link MockLlm} does with the requests one rule matches. Each
 * {@code then...} adds a step: the first matching request gets the first
 * step, the next gets the second, and the last step repeats for every
 * request after that.
 */
public final class Stubbing {

    private final MockLlm.Rule rule;

    Stubbing(MockLlm.Rule rule) {
        this.rule = rule;
    }

    /** Answers with this text. */
    public Stubbing thenReply(String text) {
        return thenReply(Reply.text(text));
    }

    /** Answers with this reply. */
    public Stubbing thenReply(Reply reply) {
        return then(new MockLlm.Step.Answer(reply.describe(), request -> reply));
    }

    /** Answers by asking for one tool call. {@code argumentsJson} is passed through as is. */
    public Stubbing thenToolCall(String functionName, String argumentsJson) {
        return thenReply(Reply.toolCall(functionName, argumentsJson));
    }

    /** Fails the way a provider would. */
    public Stubbing thenFail(Failure failure) {
        return then(new MockLlm.Step.Fail(failure));
    }

    /** Answers with a reply computed from the request. */
    public Stubbing thenAnswer(Function<ChatCompletionRequest, Reply> answer) {
        return then(new MockLlm.Step.Answer("a reply computed from the request", answer));
    }

    private Stubbing then(MockLlm.Step step) {
        rule.add(step);
        return this;
    }
}
