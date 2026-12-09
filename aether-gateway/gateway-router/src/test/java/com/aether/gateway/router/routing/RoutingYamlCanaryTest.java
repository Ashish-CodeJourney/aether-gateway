package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.canary.CanaryMode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoutingYamlCanaryTest {

    private final RoutingYamlParser parser = new RoutingYamlParser();

    private static String route(String extra) {
        return """
                providers:
                  mock:
                    baseUrl: http://localhost:8082
                routes:
                  - alias: chat
                    chain:
                      - { provider: mock, model: m }
                """ + extra;
    }

    private CanaryMode canaryFor(String yaml) {
        return parser.parse(yaml).routes().get("chat").canary();
    }

    @Test
    void canariesAreOffByDefault() {
        assertThat(canaryFor(route(""))).isEqualTo(CanaryMode.OFF);
    }

    @Test
    void parsesFlagAndBlock() {
        assertThat(canaryFor(route("    canary: flag\n"))).isEqualTo(CanaryMode.FLAG);
        assertThat(canaryFor(route("    canary: block\n"))).isEqualTo(CanaryMode.BLOCK);
    }

    @Test
    void yamlOnAndOffBooleansMeanFlagAndOff() {
        assertThat(canaryFor(route("    canary: on\n"))).isEqualTo(CanaryMode.FLAG);
        assertThat(canaryFor(route("    canary: off\n"))).isEqualTo(CanaryMode.OFF);
    }

    @Test
    void anUnknownModeIsRejected() {
        assertThatThrownBy(() -> parser.parse(route("    canary: loud\n")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("chat")
                .hasMessageContaining("loud");
    }
}
