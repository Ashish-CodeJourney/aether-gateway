package com.aether.gateway.live;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Everything the suite reports passes through here first. A provider can
 * echo a credential back in an error body, and Gemini's key travels in the
 * request URL, so a failure message is never trusted to be clean. Besides
 * the configured secrets (whole, URL-encoded, line by line, and the string
 * values of a JSON key file), bearer tokens and key query parameters are
 * masked by shape, which covers tokens minted during the run.
 */
record SecretScrubber(List<String> needles) {

    private static final String MASK = "***";
    private static final int SHORTEST_FRAGMENT = 16;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern BEARER = Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+");
    private static final Pattern KEY_PARAMETER = Pattern.compile("(?i)([?&](?:key|api[-_]?key|access_token)=)[^&\\s\"']+");

    static SecretScrubber of(Collection<String> secrets) {
        return new SecretScrubber(secrets.stream()
                .filter(secret -> secret != null && !secret.isBlank())
                .flatMap(SecretScrubber::forms)
                .distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList());
    }

    String scrub(String text) {
        if (text == null) {
            return "";
        }
        String withoutSecrets = needles.stream().reduce(text, (remaining, needle) -> remaining.replace(needle, MASK));
        return KEY_PARAMETER.matcher(BEARER.matcher(withoutSecrets).replaceAll("$1" + MASK)).replaceAll("$1" + MASK);
    }

    private static Stream<String> forms(String secret) {
        return Stream.of(
                        Stream.of(secret, URLEncoder.encode(secret, StandardCharsets.UTF_8)),
                        fragments(secret),
                        jsonValues(secret).flatMap(value -> Stream.concat(Stream.of(value), fragments(value))))
                .flatMap(form -> form);
    }

    private static Stream<String> fragments(String text) {
        return text.lines().count() < 2
                ? Stream.empty()
                : text.lines().map(String::strip).filter(line -> line.length() >= SHORTEST_FRAGMENT);
    }

    private static Stream<String> jsonValues(String secret) {
        if (!secret.strip().startsWith("{")) {
            return Stream.empty();
        }
        try {
            return JSON.readTree(secret).valueStream()
                    .filter(JsonNode::isString)
                    .map(JsonNode::asString)
                    .filter(value -> value.length() >= SHORTEST_FRAGMENT);
        } catch (JacksonException e) {
            return Stream.empty();
        }
    }
}
