package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.optimise.OptimisationSettings;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoutingYamlOptimiseTest {

    private final RoutingYamlParser parser = new RoutingYamlParser();

    private static String route(String optimiseBlock) {
        return """
                providers:
                  mock:
                    baseUrl: http://localhost:8082
                routes:
                  - alias: chat
                    chain:
                      - { provider: mock, model: m }
                """ + optimiseBlock;
    }

    private OptimisationSettings optimiseFor(String yaml) {
        return parser.parse(yaml).routes().get("chat").optimise();
    }

    @Test
    void aRouteWithoutAnOptimiseBlockHasEveryStepOff() {
        assertThat(optimiseFor(route(""))).isEqualTo(OptimisationSettings.OFF);
    }

    @Test
    void parsesEveryStepOfTheOptimiseBlock() {
        String yaml = route("""
                    optimise:
                      output_cap: 1024
                      whitespace: true
                      dedupe_system: true
                      compact_tool_schemas: 4096
                """);

        assertThat(optimiseFor(yaml)).isEqualTo(new OptimisationSettings(1024, true, true, 4096));
    }

    @Test
    void compactToolSchemasTrueUsesTheDefaultThreshold() {
        String yaml = route("""
                    optimise:
                      compact_tool_schemas: true
                """);

        assertThat(optimiseFor(yaml).compactToolSchemasAboveBytes()).isEqualTo(RoutingYamlParser.DEFAULT_COMPACT_TOOL_SCHEMAS_ABOVE_BYTES);
    }

    @Test
    void anUnknownOptimiseStepIsRejectedSoATypoIsNotSilentlyIgnored() {
        String yaml = route("""
                    optimise:
                      whitepsace: true
                """);

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("whitepsace");
    }
}
