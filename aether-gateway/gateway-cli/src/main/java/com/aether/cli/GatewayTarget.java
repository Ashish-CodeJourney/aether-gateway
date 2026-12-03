package com.aether.cli;

import java.util.Optional;

final class GatewayTarget {

    private GatewayTarget() {
    }

    static String key(String flag, Leaf.Context context, String client, String keyName) {
        return Optional.ofNullable(flag).filter(value -> !value.isBlank())
                .or(() -> context.environment().variable("AETHER_API_KEY"))
                .orElseThrow(() -> new CliException("CONFIG_MISSING", "No gateway API key for " + client,
                        "Pass --key <api-key> or set AETHER_API_KEY (create one with `aether keys create --name " + keyName + "`)",
                        CliException.CONFIG_ERROR));
    }

    static String url(String flag, Leaf.Context context) {
        return Optional.ofNullable(flag).filter(value -> !value.isBlank())
                .map(value -> value.replaceAll("/+$", ""))
                .orElseGet(() -> context.settings().url());
    }
}
