package com.aether.gateway.core.domain.experiment;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Issue #29: asks an operator-chosen judge route to score a shadow answer against the primary's, 1 (worse) to 10 (better). */
public final class ShadowJudge {

    static final int MAX_CHARS = 4000;
    private static final int MAX_ANSWER_TOKENS = 10;
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private static final String INSTRUCTION = """
            You compare two answers to the same user request. The reference answer is in production; \
            the candidate answer comes from a model under evaluation. Score the candidate from 1 to 10, \
            where 5 means as good as the reference, 1 much worse and 10 much better. \
            Reply with the number only.""";

    private ShadowJudge() {
    }

    public static ChatCompletionRequest question(String judgeRoute, String userRequest, String reference, String candidate) {
        String prompt = "User request:\n" + clip(userRequest) + "\n\nReference answer:\n" + clip(reference)
                + "\n\nCandidate answer:\n" + clip(candidate);
        return new ChatCompletionRequest(judgeRoute,
                List.of(new ChatMessage("system", INSTRUCTION), new ChatMessage("user", prompt)),
                false, 0.0, List.of(), null, null, new GenerationOptions(MAX_ANSWER_TOKENS, List.of(), null, null, null));
    }

    public static Optional<Integer> parseScore(String answer) {
        if (answer == null) {
            return Optional.empty();
        }
        Matcher matcher = NUMBER.matcher(answer);
        if (!matcher.find()) {
            return Optional.empty();
        }
        int score = Integer.parseInt(matcher.group().length() > 3 ? "0" : matcher.group());
        return score >= 1 && score <= 10 ? Optional.of(score) : Optional.empty();
    }

    private static String clip(String text) {
        String value = text == null ? "" : text;
        return value.length() > MAX_CHARS ? value.substring(0, MAX_CHARS) : value;
    }
}
