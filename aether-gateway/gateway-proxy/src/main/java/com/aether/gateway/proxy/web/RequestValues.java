package com.aether.gateway.proxy.web;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Reads the optional values of a request that arrives as a JSON tree. A
 * missing or null field is null. One of the wrong type is an
 * {@link IllegalArgumentException} that names it, because reading it as
 * absent would drop a parameter the caller believes to be applied.
 */
public final class RequestValues {

    private static final String UNREADABLE = "The request body is not valid JSON or is missing.";

    private RequestValues() {
    }

    public static Double number(JsonNode object, String field) {
        JsonNode value = object.path(field);
        if (isAbsent(value)) {
            return null;
        }
        double number = asNumber(value);
        if (!Double.isFinite(number)) {
            throw new IllegalArgumentException(field + " must be a number");
        }
        return number;
    }

    /** {@code 5.0} is the integer 5; {@code 5.5} is not one. */
    public static Integer wholeNumber(JsonNode object, String field) {
        JsonNode value = object.path(field);
        if (isAbsent(value)) {
            return null;
        }
        double number = asNumber(value);
        if (number != Math.rint(number) || Math.abs(number) > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(field + " must be a whole number of at most " + Integer.MAX_VALUE);
        }
        return (int) number;
    }

    public static Boolean flag(JsonNode object, String field) {
        JsonNode value = object.path(field);
        if (isAbsent(value)) {
            return null;
        }
        if (!value.isBoolean()) {
            throw new IllegalArgumentException(field + " must be true or false");
        }
        return value.asBoolean();
    }

    /** The text of a field the request cannot do without, named {@code path} to the caller. */
    public static String requiredText(JsonNode object, String field, String path) {
        JsonNode value = object.path(field);
        if (value.isMissingNode() || value.isContainer()) {
            throw new IllegalArgumentException(path + " must be a string");
        }
        return value.asString("");
    }

    /** What to tell the caller about a body that could not be read, with the place where Jackson says so. */
    static String whyUnreadable(Throwable failure) {
        String reason = causes(failure).filter(IllegalArgumentException.class::isInstance).map(Throwable::getMessage).findFirst().orElse(null);
        String place = causes(failure).filter(JacksonException.class::isInstance).map(JacksonException.class::cast)
                .map(RequestValues::place).filter(path -> !path.isEmpty()).findFirst().orElse(null);
        if (place == null) {
            return UNREADABLE;
        }
        return place + (reason == null ? " has a value of the wrong type" : ": " + reason);
    }

    private static Stream<Throwable> causes(Throwable failure) {
        return Stream.iterate(failure, cause -> cause != null, Throwable::getCause).limit(10);
    }

    private static String place(JacksonException failure) {
        return failure.getPath().stream()
                .map(step -> step.getPropertyName() == null ? "[" + step.getIndex() + "]" : "." + step.getPropertyName())
                .collect(Collectors.joining()).replaceFirst("^\\.", "");
    }

    private static boolean isAbsent(JsonNode value) {
        return value.isMissingNode() || value.isNull();
    }

    private static double asNumber(JsonNode value) {
        return value.isNumber() ? value.asDouble(Double.NaN) : Double.NaN;
    }
}
