package com.aether.gateway.starter.guide;

import org.springframework.stereotype.Component;

/** Stands for the application's own code: takes a tool call's arguments and returns its result, both JSON. */
@Component
class Orders {

    String lookUp(String argumentsJson) {
        return argumentsJson.contains("A-1001") ? "{\"status\": \"shipped\"}" : "{\"error\": \"no such order\"}";
    }
}
