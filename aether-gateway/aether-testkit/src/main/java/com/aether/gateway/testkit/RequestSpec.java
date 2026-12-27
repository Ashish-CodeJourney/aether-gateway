package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A request description built from conditions that must all hold. Start
 * with {@link RequestMatchers#request()}. Instances are immutable; every
 * condition returns a new spec.
 */
public final class RequestSpec implements RequestMatcher {

    static final RequestSpec EMPTY = new RequestSpec(List.of());

    private record Condition(String description, Predicate<ChatCompletionRequest> test) {
    }

    private final List<Condition> conditions;

    private RequestSpec(List<Condition> conditions) {
        this.conditions = conditions;
    }

    /** The request asks for exactly this model. Through a gateway this is the route's upstream model for the provider. */
    public RequestSpec model(String model) {
        return and("model is " + Text.quoted(model, 80), request -> request.model().equals(model));
    }

    /** The last {@code user} message contains this text. */
    public RequestSpec lastUserMessageContains(String text) {
        return and("last user message contains " + Text.quoted(text, 80),
                request -> lastUserMessage(request).filter(content -> content.contains(text)).isPresent());
    }

    /** The last {@code user} message contains a match of this regular expression; anchor it with {@code ^...$} to match the whole message. */
    public RequestSpec lastUserMessageMatches(String regex) {
        Pattern pattern = Pattern.compile(regex);
        return and("last user message matches /" + regex + "/",
                request -> lastUserMessage(request).filter(content -> pattern.matcher(content).find()).isPresent());
    }

    /** Any {@code system} message contains this text. */
    public RequestSpec systemPromptContains(String text) {
        return and("system prompt contains " + Text.quoted(text, 80),
                request -> request.messages().stream()
                        .anyMatch(message -> "system".equals(message.role()) && message.content().contains(text)));
    }

    /** Any message of any role contains this text. */
    public RequestSpec promptContains(String text) {
        return and("prompt contains " + Text.quoted(text, 80),
                request -> request.messages().stream().anyMatch(message -> message.content().contains(text)));
    }

    /** The message contents of every role, joined by newlines, contain a match of this regular expression. */
    public RequestSpec promptMatches(String regex) {
        Pattern pattern = Pattern.compile(regex);
        return and("prompt matches /" + regex + "/",
                request -> pattern.matcher(request.messages().stream().map(ChatMessage::content).collect(Collectors.joining("\n"))).find());
    }

    /** The request offers a function tool with this name. */
    public RequestSpec hasTool(String functionName) {
        return and("request offers tool " + Text.quoted(functionName, 80), request -> ToolNames.of(request).contains(functionName));
    }

    /**
     * Any other condition on the domain request. {@code description}
     * completes the sentence "when ..." in failure messages, for example
     * {@code "temperature is zero"}.
     */
    public RequestSpec matching(String description, Predicate<ChatCompletionRequest> condition) {
        return and(description, condition);
    }

    @Override
    public boolean matches(ChatCompletionRequest request) {
        return conditions.stream().allMatch(condition -> condition.test().test(request));
    }

    @Override
    public String describe() {
        if (conditions.isEmpty()) {
            return RequestMatchers.anyRequest().describe();
        }
        return conditions.stream().map(Condition::description).collect(Collectors.joining(" and "));
    }

    private RequestSpec and(String description, Predicate<ChatCompletionRequest> test) {
        return new RequestSpec(Stream.concat(conditions.stream(), Stream.of(new Condition(description, test))).toList());
    }

    private static Optional<String> lastUserMessage(ChatCompletionRequest request) {
        return request.messages().reversed().stream()
                .filter(message -> "user".equals(message.role()))
                .map(ChatMessage::content)
                .findFirst();
    }
}
