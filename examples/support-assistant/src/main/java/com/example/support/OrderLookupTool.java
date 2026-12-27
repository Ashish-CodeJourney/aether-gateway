package com.example.support;

import com.aether.gateway.core.domain.ToolCall;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one tool the model may call. Aether carries tool definitions and
 * arguments as OpenAI-format JSON text and translates them for providers
 * that use another format, so the definition is written once.
 */
@Component
class OrderLookupTool {

    static final String NAME = "lookup_order";

    private static final String DEFINITION = """
            {
              "type": "function",
              "function": {
                "name": "lookup_order",
                "description": "Look up the status, carrier and estimated delivery date of a customer's order.",
                "parameters": {
                  "type": "object",
                  "properties": {
                    "orderId": {"type": "string", "description": "The order id, for example A-1001"}
                  },
                  "required": ["orderId"]
                }
              }
            }
            """;

    private final OrderRepository orders;
    private final JsonMapper json;

    OrderLookupTool(OrderRepository orders, JsonMapper json) {
        this.orders = orders;
        this.json = json;
    }

    String definition() {
        return DEFINITION;
    }

    /** The tool result to send back to the model. A problem is a result too, so the model can react to it. */
    String run(ToolCall call) {
        if (!NAME.equals(call.functionName())) {
            return json.writeValueAsString(new Problem("unknown_tool", call.functionName()));
        }
        return orderId(call.argumentsJson())
                .map(id -> orders.findById(id)
                        .map(json::writeValueAsString)
                        .orElseGet(() -> json.writeValueAsString(new Problem("order_not_found", id))))
                .orElseGet(() -> json.writeValueAsString(new Problem("invalid_arguments", "expected {\"orderId\": \"...\"}")));
    }

    private Optional<String> orderId(String argumentsJson) {
        try {
            return Optional.ofNullable(json.readTree(argumentsJson).get("orderId"))
                    .filter(JsonNode::isString)
                    .map(JsonNode::asString);
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }

    private record Problem(String error, String detail) {
    }
}
