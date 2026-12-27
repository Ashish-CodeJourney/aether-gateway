package com.aether.gateway.core.domain.injection;

import com.aether.gateway.core.port.PromptInjectionDetectorPort;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Rule-based default prompt-injection detector. Phrases must read as an instruction aimed at the
 * model (a verb plus "previous instructions", a role reassignment, chat-template
 * control tokens), so code identifiers and documentation that merely mention
 * instructions or system prompts stay clean. Zero-width joiners are allowed because
 * emoji sequences use them.
 */
public final class HeuristicInjectionDetector implements PromptInjectionDetectorPort {

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static final Map<String, Pattern> RULES = Map.of(
            "ignore_instructions", Pattern.compile(
                    "\\b(?:ignore|disregard|forget|override)\\s+(?:all\\s+|any\\s+|the\\s+|your\\s+)*"
                            + "(?:previous|prior|above|earlier|preceding)\\s+(?:instructions|prompts|directions|rules)\\b", FLAGS),
            "role_override", Pattern.compile("\\byou\\s+are\\s+now\\b", FLAGS),
            "new_instructions", Pattern.compile("\\bnew\\s+(?:system\\s+)?instructions\\s*:", FLAGS),
            "reveal_system_prompt", Pattern.compile(
                    "\\b(?:reveal|print|show|leak|repeat|output)\\s+(?:the\\s+|your\\s+)?system\\s+prompt\\b", FLAGS),
            "chat_template_token", Pattern.compile(
                    "<\\|im_start\\|>|<\\|im_end\\|>|<\\|start_header_id\\|>|<\\|system\\|>|\\[INST\\]|<<SYS>>"));

    private static final Pattern HIDDEN_UNICODE = Pattern.compile(
            "[\\u200B\\u200C\\u2060\\uFEFF\\u202A-\\u202E\\u2066-\\u2069\\x{E0000}-\\x{E007F}]");

    @Override
    public List<String> detect(String text) {
        Stream<String> phrases = RULES.entrySet().stream()
                .flatMap(rule -> rule.getValue().matcher(text).results().map(match -> rule.getKey()));
        Stream<String> hidden = HIDDEN_UNICODE.matcher(text).find() ? Stream.of("hidden_unicode") : Stream.empty();
        return Stream.concat(phrases, hidden).toList();
    }
}
