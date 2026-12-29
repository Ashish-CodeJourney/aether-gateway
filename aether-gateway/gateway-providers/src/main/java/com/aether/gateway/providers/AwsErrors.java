package com.aether.gateway.providers;

import org.springframework.http.HttpHeaders;
import tools.jackson.databind.JsonNode;

import java.util.Optional;

/** The name AWS services give an error, in a header or in the body, with a namespace before it or an address after it. */
final class AwsErrors {

    private AwsErrors() {
    }

    static Optional<String> nameIn(HttpHeaders headers) {
        return nameOf(headers.getFirst("x-amzn-ErrorType"));
    }

    static Optional<String> nameIn(JsonNode body) {
        return nameOf(body.path("__type").asString(""));
    }

    private static Optional<String> nameOf(String text) {
        return Optional.ofNullable(text)
                .map(name -> name.substring(name.indexOf('#') + 1))
                .map(name -> name.contains(":") ? name.substring(0, name.indexOf(':')) : name)
                .filter(name -> !name.isBlank());
    }
}
