package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ProviderErrorCode;
import com.aether.gateway.core.domain.UpstreamFailure;
import org.springframework.http.HttpHeaders;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Whether an error response says that the provider refused the key it was
 * called with. Every provider answers 401 or 403 for that in some cases,
 * and some answer 400, which otherwise means that the request is at fault:
 *
 * <ul>
 *   <li>Gemini answers a key that is not valid or has expired with 400
 *       and the reason {@code API_KEY_INVALID} in {@code error.details};</li>
 *   <li>xAI answers an incorrect key with 400 and says so only in its message;</li>
 *   <li>Amazon Bedrock answers a signature it cannot use with 400 and
 *       {@code IncompleteSignature} or {@code NotAuthorized}.</li>
 * </ul>
 *
 * A compatible server that gives a 400 one of the names other providers
 * use for a refused key is taken at its word. Such a 400 is reported as a
 * 401, so that nobody is told that their request was wrong.
 */
final class RefusedKeys {

    private static final int BAD_REQUEST = 400;
    private static final int UNAUTHORIZED = 401;
    private static final int FORBIDDEN = 403;
    private static final Set<String> NAMES = Set.of(
            "API_KEY_INVALID", "UNAUTHENTICATED", "invalid_api_key", "authentication_error",
            "IncompleteSignature", "NotAuthorized", "InvalidSignatureException", "InvalidClientTokenId", "UnrecognizedClientException",
            "ExpiredTokenException");
    private static final String XAI_MESSAGE = "Incorrect API key provided";

    private RefusedKeys() {
    }

    /** {@code body} is the whole error response; what it says is not kept, except the provider's name for the error. */
    static Optional<UpstreamFailure> in(int status, HttpHeaders headers, JsonNode body) {
        List<String> names = namesIn(headers, body);
        if (status == UNAUTHORIZED || status == FORBIDDEN) {
            return Optional.of(refused(status, names));
        }
        return status == BAD_REQUEST && (names.stream().anyMatch(NAMES::contains) || body.path("error").asString("").startsWith(XAI_MESSAGE))
                ? Optional.of(refused(UNAUTHORIZED, names))
                : Optional.empty();
    }

    private static UpstreamFailure refused(int status, List<String> names) {
        return UpstreamFailure.credentialsRefused(status)
                .withProviderCode(names.stream().filter(NAMES::contains).findFirst().or(() -> names.stream().findFirst()));
    }

    /** Most telling first. A number is the status over again, not a name. */
    private static List<String> namesIn(HttpHeaders headers, JsonNode body) {
        JsonNode error = body.path("error");
        Stream<String> reasons = error.path("details").valueStream().map(detail -> detail.path("reason").asString(""));
        Stream<String> others = Stream.of(
                AwsErrors.nameIn(headers).orElse(""),
                AwsErrors.nameIn(body).orElse(""),
                error.path("code").asString(""),
                error.path("type").asString(""),
                error.path("status").asString(""),
                body.path("code").asString(""));
        return Stream.concat(reasons, others)
                .filter(name -> !name.chars().allMatch(Character::isDigit))
                .filter(name -> ProviderErrorCode.usable(Optional.of(name)).isPresent())
                .toList();
    }
}
