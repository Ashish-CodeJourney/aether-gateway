package com.aether.gateway.proxy.web;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdDeserializer;

/** Jackson reads {@code 5.5} as the integer 5. For a parameter that would be another value than the caller asked for. */
abstract class WholeNumberDeserializer<T extends Number> extends StdDeserializer<T> {

    private final Class<T> type;

    private WholeNumberDeserializer(Class<T> type) {
        super(type);
        this.type = type;
    }

    @Override
    public T deserialize(JsonParser parser, DeserializationContext context) {
        if (parser.hasToken(JsonToken.VALUE_NUMBER_FLOAT)) {
            double number = parser.getDoubleValue();
            if (number != Math.rint(number)) {
                return type.cast(context.handleWeirdNumberValue(type, number, "not a whole number"));
            }
        }
        return context.readValue(parser, type);
    }

    static final class OfInteger extends WholeNumberDeserializer<Integer> {
        OfInteger() {
            super(Integer.class);
        }
    }

    static final class OfLong extends WholeNumberDeserializer<Long> {
        OfLong() {
            super(Long.class);
        }
    }
}
