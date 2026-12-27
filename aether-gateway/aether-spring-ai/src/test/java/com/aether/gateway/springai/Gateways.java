package com.aether.gateway.springai;

import com.aether.gateway.testkit.AetherTestGateway;

final class Gateways {

    static final String ROUTE = "support";

    private Gateways() {
    }

    static AetherChatModel chatModelOn(AetherTestGateway gateway) {
        return chatModelOn(gateway, AetherChatOptions.builder().model(ROUTE).build());
    }

    static AetherChatModel chatModelOn(AetherTestGateway gateway, AetherChatOptions defaults) {
        return AetherChatModel.builder().chat(gateway).stream(gateway).defaultOptions(defaults).build();
    }
}
