package com.aether.gateway.core.domain.credentials;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Issue #115: redacts common provider-key shapes from text bound for a
 * log - OpenAI/Anthropic/OpenRouter {@code sk-} keys, Google {@code AIza}
 * keys and {@code ya29.} tokens, AWS access key ids, Groq and xAI keys,
 * this gateway's own {@code aeth_} keys, bearer tokens and
 * {@code api_key}/{@code x-api-key} assignments. A safety net, not a
 * licence to log secrets: nothing in the gateway logs a key on purpose.
 */
public final class SecretScrubber {

    public static final String REDACTED = "[REDACTED]";

    private static final List<Pattern> WHOLE = List.of(
            Pattern.compile("\\bsk-[A-Za-z0-9_-]{16,}"),
            Pattern.compile("\\bAIza[0-9A-Za-z_-]{30,}"),
            Pattern.compile("\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b"),
            Pattern.compile("\\bgsk_[A-Za-z0-9]{20,}"),
            Pattern.compile("\\bxai-[A-Za-z0-9]{20,}"),
            Pattern.compile("\\bya29\\.[0-9A-Za-z_-]{10,}"),
            Pattern.compile("\\baeth_[A-Za-z0-9_-]{16,}"));

    private static final List<Pattern> LABELLED = List.of(
            Pattern.compile("(?i)(\\bbearer\\s+)[A-Za-z0-9._~+/=-]{16,}"),
            Pattern.compile("(?i)(\\b(?:x-goog-api-key|x-api-key|api[_-]?key)[\"']?\\s*[:=]\\s*[\"']?)[^\\s\"'&,;}]{8,}"));

    private SecretScrubber() {
    }

    public static String scrub(String text) {
        if (text == null) {
            return null;
        }
        String scrubbed = text;
        for (Pattern pattern : WHOLE) {
            scrubbed = pattern.matcher(scrubbed).replaceAll(REDACTED);
        }
        for (Pattern pattern : LABELLED) {
            scrubbed = pattern.matcher(scrubbed).replaceAll(match -> Matcher.quoteReplacement(match.group(1) + REDACTED));
        }
        return scrubbed;
    }
}
