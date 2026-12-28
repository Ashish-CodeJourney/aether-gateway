package com.aether.gateway.router.routing;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A chain member naming a provider the file does not declare is a load error, not a member skipped at request time. */
class RoutingYamlUndeclaredProviderTest {

    private final RoutingYamlParser parser = new RoutingYamlParser();

    @Test
    void theRefusalNamesTheRouteTheUnknownProviderAndTheDeclaredOnes() {
        String yaml = """
                providers:
                  openai:
                    type: openai
                  claude:
                    type: anthropic
                routes:
                  - alias: chat
                    chain:
                      - { provider: claude, model: m1 }
                      - { provider: opnai, model: m2 }
                """;

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessage("Route 'chat' chain member 2 names provider 'opnai', which is not declared under 'providers'."
                        + " Declared providers: claude, openai");
    }

    @Test
    void aFileThatDeclaresNoProvidersSaysSo() {
        String yaml = """
                routes:
                  - alias: chat
                    chain:
                      - { provider: openai, model: m1 }
                """;

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Route 'chat' chain member 1 names provider 'openai'")
                .hasMessageEndingWith("Declared providers: none");
    }

    @Test
    void aRouteUsedOnlyByAnotherRouteIsCheckedToo() {
        String yaml = """
                providers:
                  local:
                    type: echo
                routes:
                  - alias: cheap
                    chain:
                      - { provider: local, model: m1 }
                  - alias: strong
                    chain:
                      - { provider: locl, model: m1 }
                  - alias: auto
                    strategy: tiered
                    tiers: { cheap: cheap, strong: strong }
                """;

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Route 'strong' chain member 1 names provider 'locl'");
    }
}
