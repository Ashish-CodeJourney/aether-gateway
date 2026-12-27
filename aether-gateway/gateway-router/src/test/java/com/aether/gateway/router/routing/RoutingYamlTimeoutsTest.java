package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Issue #193: the {@code timeouts:} block of a provider and of a chain route in routing.yaml. */
class RoutingYamlTimeoutsTest {

    private final RoutingYamlParser parser = new RoutingYamlParser();

    private static String yaml(String providerTimeouts, String routeTimeouts) {
        return """
                providers:
                  openai:
                    type: openai
                    baseUrl: https://api.openai.com/v1
                %s
                  ollama:
                    type: ollama
                    baseUrl: https://ollama.internal
                routes:
                  - alias: chat
                    chain:
                      - { provider: openai, model: gpt-4o-mini }
                      - { provider: ollama, model: llama3.2 }
                %s
                  - alias: slow
                    chain:
                      - { provider: openai, model: o3 }
                """.formatted(providerTimeouts.indent(4).stripTrailing(), routeTimeouts.indent(4).stripTrailing());
    }

    private TimeoutOverrides providerTimeouts(String block) {
        return parser.parse(yaml(block, "")).providers().get("openai").timeouts().own();
    }

    private TimeoutOverrides routeTimeouts(String block) {
        return parser.parse(yaml("", block)).routes().get("chat").timeouts();
    }

    @Test
    void aProviderAndARouteWithoutTheBlockInheritEveryLimit() {
        LoadedRoutingConfig config = parser.parse(yaml("", ""));

        assertThat(config.providers().get("openai").timeouts().own().isEmpty()).isTrue();
        assertThat(config.routes().get("chat").timeouts().isEmpty()).isTrue();
    }

    @Test
    void aProviderSetsItsConnectResponseFirstChunkAndStreamIdleLimits() {
        TimeoutOverrides timeouts = providerTimeouts("""
                timeouts:
                  connect: 2s
                  response: 5m
                  firstChunk: 90s
                  streamIdle: 500ms
                """);

        assertThat(timeouts.get(UpstreamLimit.CONNECT)).contains(Duration.ofSeconds(2));
        assertThat(timeouts.get(UpstreamLimit.RESPONSE)).contains(Duration.ofMinutes(5));
        assertThat(timeouts.get(UpstreamLimit.FIRST_CHUNK)).contains(Duration.ofSeconds(90));
        assertThat(timeouts.get(UpstreamLimit.STREAM_IDLE)).contains(Duration.ofMillis(500));
        assertThat(timeouts.get(UpstreamLimit.REQUEST)).isEmpty();
    }

    @Test
    void aRouteSetsItsResponseFirstChunkStreamIdleAndWholeRequestLimits() {
        TimeoutOverrides timeouts = routeTimeouts("""
                timeouts:
                  request: 30s
                  response: 20s
                  firstChunk: 10s
                  streamIdle: 15s
                """);

        assertThat(timeouts.get(UpstreamLimit.REQUEST)).contains(Duration.ofSeconds(30));
        assertThat(timeouts.get(UpstreamLimit.RESPONSE)).contains(Duration.ofSeconds(20));
        assertThat(timeouts.get(UpstreamLimit.FIRST_CHUNK)).contains(Duration.ofSeconds(10));
        assertThat(timeouts.get(UpstreamLimit.STREAM_IDLE)).contains(Duration.ofSeconds(15));
        assertThat(timeouts.get(UpstreamLimit.CONNECT)).isEmpty();
    }

    @Test
    void theTwoWordLimitsMayAlsoBeWrittenInSnakeCase() {
        TimeoutOverrides timeouts = routeTimeouts("""
                timeouts:
                  first_chunk: 10s
                  stream_idle: 15s
                """);

        assertThat(timeouts.get(UpstreamLimit.FIRST_CHUNK)).contains(Duration.ofSeconds(10));
        assertThat(timeouts.get(UpstreamLimit.STREAM_IDLE)).contains(Duration.ofSeconds(15));
    }

    @ParameterizedTest
    @CsvSource({"250ms,PT0.25S", "45s,PT45S", "3m,PT3M", "1h,PT1H", "PT1M30S,PT1M30S", "pt20s,PT20S", "1.5s,PT1.5S"})
    void aDurationIsANumberWithAUnitOrIso8601(String written, Duration expected) {
        assertThat(routeTimeouts("timeouts:\n  response: " + written + "\n").get(UpstreamLimit.RESPONSE)).contains(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"30", "soon", "10 parsecs", "5d", "-", "s", "1e3s"})
    void aDurationThatCannotBeReadIsRefusedNamingTheRouteTheLimitAndTheValue(String written) {
        assertThatThrownBy(() -> routeTimeouts("timeouts:\n  response: \"" + written + "\"\n"))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasNoCause()
                .hasMessageContaining("Route 'chat'")
                .hasMessageContaining("timeouts.response")
                .hasMessageContaining(written)
                .hasMessageContaining("30s");
    }

    @Test
    void aBareNumberIsRefusedBecauseItsUnitIsAnyonesGuess() {
        assertThatThrownBy(() -> providerTimeouts("timeouts:\n  connect: 5\n"))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasNoCause()
                .hasMessageContaining("Provider 'openai'")
                .hasMessageContaining("timeouts.connect")
                .hasMessageContaining("unit");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0s", "0ms", "-5s", "PT0S", "61m", "2h", "PT24H"})
    void aLimitOfZeroBelowZeroOrOverAnHourIsRefusedWhenTheFileIsLoaded(String written) {
        assertThatThrownBy(() -> providerTimeouts("timeouts:\n  response: \"" + written + "\"\n"))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasNoCause()
                .hasMessageContaining("Provider 'openai'")
                .hasMessageContaining("timeouts.response")
                .hasMessageContaining("longer than zero and at most 1h");
    }

    @Test
    void anUnknownLimitIsRefusedNamingTheOnesThatExist() {
        assertThatThrownBy(() -> providerTimeouts("timeouts:\n  read: 5s\n"))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasNoCause()
                .hasMessageContaining("Provider 'openai'")
                .hasMessageContaining("timeouts.read")
                .hasMessageContaining("connect, response, firstChunk, streamIdle");
        assertThatThrownBy(() -> routeTimeouts("timeouts:\n  total: 5s\n"))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasNoCause()
                .hasMessageContaining("Route 'chat'")
                .hasMessageContaining("timeouts.total")
                .hasMessageContaining("request, response, firstChunk, streamIdle");
    }

    @Test
    void aWholeRequestLimitOnAProviderIsRefusedBecauseItBelongsToARoute() {
        assertThatThrownBy(() -> providerTimeouts("timeouts:\n  request: 30s\n"))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasNoCause()
                .hasMessageContaining("Provider 'openai'")
                .hasMessageContaining("timeouts.request")
                .hasMessageContaining("route");
    }

    @Test
    void aConnectLimitOnARouteIsRefusedBecauseItBelongsToAProvider() {
        assertThatThrownBy(() -> routeTimeouts("timeouts:\n  connect: 2s\n"))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasNoCause()
                .hasMessageContaining("Route 'chat'")
                .hasMessageContaining("timeouts.connect")
                .hasMessageContaining("provider");
    }

    @ParameterizedTest
    @ValueSource(strings = {"9223372036854775808ms", "99999999999999999999h", "2562048h", "18446744073709551617s"})
    void aNumberTooLargeToBeADurationIsRefusedAsOutOfRangeAndNotReadAsSomethingElse(String written) {
        assertThatThrownBy(() -> providerTimeouts("timeouts:\n  response: \"" + written + "\"\n"))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Provider 'openai'")
                .hasMessageContaining("timeouts.response")
                .hasMessageContaining("longer than zero and at most 1h")
                .hasMessageContaining(written);
    }

    @Test
    void theLimitOfABatchTransferIsRefusedOnAProviderAndOnARouteBecauseItIsSetForTheWholeGateway() {
        assertThatThrownBy(() -> providerTimeouts("timeouts:\n  batchTransfer: 45m\n"))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Provider 'openai'")
                .hasMessageContaining("timeouts.batchTransfer")
                .hasMessageContaining("aether.routing.timeouts.batch-transfer");
        assertThatThrownBy(() -> routeTimeouts("timeouts:\n  batch_transfer: 45m\n"))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Route 'chat'")
                .hasMessageContaining("timeouts.batchTransfer")
                .hasMessageContaining("aether.routing.timeouts.batch-transfer");
    }

    @Test
    void aBlockThatIsNotAMapIsRefused() {
        assertThatThrownBy(() -> routeTimeouts("timeouts: 30s\n"))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasNoCause()
                .hasMessageContaining("Route 'chat'")
                .hasMessageContaining("timeouts");
    }

    @Test
    void aTieredOrAbRouteCannotSetLimitsBecauseItHasNoChainOfItsOwn() {
        String tiered = yaml("", "") + """
                  - alias: smart
                    strategy: tiered
                    tiers: { cheap: chat, strong: slow }
                    timeouts: { response: 10s }
                """;
        String ab = yaml("", "") + """
                  - alias: split
                    strategy: ab
                    arms:
                      - { name: a, route: chat, weight: 1 }
                      - { name: b, route: slow, weight: 1 }
                    timeouts: { response: 10s }
                """;

        assertThatThrownBy(() -> parser.parse(tiered))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasNoCause()
                .hasMessageContaining("Route 'smart'")
                .hasMessageContaining("chain routes");
        assertThatThrownBy(() -> parser.parse(ab))
                .isExactlyInstanceOf(RoutingConfigurationException.class)
                .hasNoCause()
                .hasMessageContaining("Route 'split'")
                .hasMessageContaining("chain routes");
    }

    @Test
    void aProvidersConnectionIsGivenTheLongestLimitAnyRouteThroughItAsksFor() {
        LoadedRoutingConfig config = parser.parse("""
                providers:
                  openai:
                    type: openai
                    baseUrl: https://api.openai.com/v1
                    timeouts: { response: 30s }
                  ollama:
                    type: ollama
                    baseUrl: https://ollama.internal
                routes:
                  - alias: fast
                    chain:
                      - { provider: openai, model: gpt-4o-mini }
                    timeouts: { response: 10s, streamIdle: 20s }
                  - alias: deep
                    chain:
                      - { provider: openai, model: o3 }
                    timeouts: { response: 10m, firstChunk: 8m, request: 20m }
                  - alias: local
                    chain:
                      - { provider: ollama, model: llama3.2 }
                """);

        ProviderTimeouts openai = config.providers().get("openai").timeouts();
        assertThat(openai.own()).isEqualTo(TimeoutOverrides.of(Map.of(UpstreamLimit.RESPONSE, Duration.ofSeconds(30))));
        assertThat(openai.connection(UpstreamTimeouts.DEFAULTS).response()).isEqualTo(Duration.ofMinutes(10));
        assertThat(openai.connection(UpstreamTimeouts.DEFAULTS).firstChunk()).isEqualTo(Duration.ofMinutes(8));
        assertThat(openai.connection(UpstreamTimeouts.DEFAULTS).streamIdle()).isEqualTo(Duration.ofMinutes(2));
        assertThat(openai.connection(UpstreamTimeouts.DEFAULTS).connect()).isEqualTo(Duration.ofSeconds(5));
        assertThat(config.providers().get("ollama").timeouts().connection(UpstreamTimeouts.DEFAULTS)).isEqualTo(UpstreamTimeouts.DEFAULTS);
    }

    @Test
    void aRouteShorterThanItsProviderLeavesTheProvidersConnectionAlone() {
        LoadedRoutingConfig config = parser.parse(yaml("timeouts: { response: 5m }", "timeouts: { response: 10s }"));

        assertThat(config.providers().get("openai").timeouts().connection(UpstreamTimeouts.DEFAULTS).response())
                .isEqualTo(Duration.ofMinutes(5));
    }
}
