package com.aether.gateway.router.routing;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;

import com.aether.gateway.core.domain.experiment.AbArm;
import com.aether.gateway.core.domain.experiment.AbStickiness;
import com.aether.gateway.core.domain.experiment.ShadowPolicy;
import com.aether.gateway.core.domain.tiering.HeuristicTierClassifier;
import com.aether.gateway.core.domain.tiering.TierMode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoutingYamlParserTest {

    private final RoutingYamlParser parser = new RoutingYamlParser();

    private static final String TIER_ROUTES = """
            providers:
              small:
                baseUrl: http://localhost:8082
              frontier:
                baseUrl: http://localhost:8083
            routes:
              - alias: smart-cheap
                chain:
                  - { provider: small, model: small-model }
              - alias: smart-strong
                chain:
                  - { provider: frontier, model: frontier-model }
            """;

    @Test
    void parsesATieredRouteWithItsTierAliasesModeAndHeuristicThresholds() {
        String yaml = TIER_ROUTES + """
                  - alias: smart
                    strategy: tiered
                    mode: shadow
                    tiers:
                      cheap: smart-cheap
                      strong: smart-strong
                    classifier:
                      type: heuristic
                      maxPromptChars: 500
                      maxMessages: 3
                """;

        var tiering = parser.parse(yaml).routes().get("smart").tiering().orElseThrow();

        assertThat(tiering.cheapAlias()).isEqualTo("smart-cheap");
        assertThat(tiering.strongAlias()).isEqualTo("smart-strong");
        assertThat(tiering.mode()).isEqualTo(TierMode.SHADOW);
        assertThat(tiering.classifier()).isEqualTo(new HeuristicTierClassifier(500, 3));
    }

    @Test
    void aTieredRouteDefaultsToActiveModeAndTheDefaultHeuristic() {
        String yaml = TIER_ROUTES + """
                  - alias: smart
                    strategy: tiered
                    tiers: { cheap: smart-cheap, strong: smart-strong }
                """;

        var tiering = parser.parse(yaml).routes().get("smart").tiering().orElseThrow();

        assertThat(tiering.mode()).isEqualTo(TierMode.ACTIVE);
        assertThat(tiering.classifier()).isEqualTo(HeuristicTierClassifier.defaults());
    }

    @Test
    void parsesAModelClassifierWithItsRouteAndLatencyBudget() {
        String yaml = TIER_ROUTES + """
                  - alias: smart
                    strategy: tiered
                    tiers: { cheap: smart-cheap, strong: smart-strong }
                    classifier: { type: model, route: smart-cheap, timeoutMs: 150 }
                """;

        var tiering = parser.parse(yaml).routes().get("smart").tiering().orElseThrow();

        assertThat(tiering.classifier()).isEqualTo(
                com.aether.gateway.core.domain.tiering.ModelTierClassifier.unbound("smart-cheap", java.time.Duration.ofMillis(150)));
    }

    @Test
    void aModelClassifierDefaultsToAFiveHundredMillisecondBudget() {
        String yaml = TIER_ROUTES + """
                  - alias: smart
                    strategy: tiered
                    tiers: { cheap: smart-cheap, strong: smart-strong }
                    classifier: { type: model, route: smart-cheap }
                """;

        var classifier = parser.parse(yaml).routes().get("smart").tiering().orElseThrow().classifier();

        assertThat(classifier).isEqualTo(
                com.aether.gateway.core.domain.tiering.ModelTierClassifier.unbound("smart-cheap", java.time.Duration.ofMillis(500)));
    }

    @Test
    void refusesAModelClassifierWithoutAChainRoute() {
        String missing = TIER_ROUTES + """
                  - alias: smart
                    strategy: tiered
                    tiers: { cheap: smart-cheap, strong: smart-strong }
                    classifier: { type: model }
                """;
        String undefined = TIER_ROUTES + """
                  - alias: smart
                    strategy: tiered
                    tiers: { cheap: smart-cheap, strong: smart-strong }
                    classifier: { type: model, route: nowhere }
                """;

        assertThatThrownBy(() -> parser.parse(missing)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("classifier.route");
        assertThatThrownBy(() -> parser.parse(undefined)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("nowhere");
    }

    @Test
    void aChainRouteHasNoTiering() {
        assertThat(parser.parse(TIER_ROUTES).routes().get("smart-cheap").tiering()).isEmpty();
    }

    @Test
    void refusesATieredRouteWhoseTierIsNotADefinedRoute() {
        String yaml = TIER_ROUTES + """
                  - alias: smart
                    strategy: tiered
                    tiers: { cheap: nowhere, strong: smart-strong }
                """;

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nowhere");
    }

    @Test
    void refusesATieredRouteWhoseTierIsItselfTiered() {
        String yaml = TIER_ROUTES + """
                  - alias: smart
                    strategy: tiered
                    tiers: { cheap: smart-cheap, strong: smart-strong }
                  - alias: smarter
                    strategy: tiered
                    tiers: { cheap: smart, strong: smart-strong }
                """;

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'smart'");
    }

    @Test
    void parsesAnAbRouteWithWeightedArmsAndStickiness() {
        String yaml = TIER_ROUTES + """
                  - alias: smart-ab
                    strategy: ab
                    sticky: session
                    arms:
                      - { name: control, route: smart-strong, weight: 90 }
                      - { name: candidate, route: smart-cheap, weight: 10 }
                """;

        var split = parser.parse(yaml).routes().get("smart-ab").abSplit().orElseThrow();

        assertThat(split.arms()).containsExactly(
                new AbArm("control", "smart-strong", 90),
                new AbArm("candidate", "smart-cheap", 10));
        assertThat(split.stickiness()).isEqualTo(AbStickiness.SESSION);
    }

    @Test
    void anAbRouteIsStickyPerKeyByDefaultAndChainRoutesHaveNoSplit() {
        String yaml = TIER_ROUTES + """
                  - alias: smart-ab
                    strategy: ab
                    arms:
                      - { name: a, route: smart-strong, weight: 1 }
                      - { name: b, route: smart-cheap, weight: 1 }
                """;

        var routes = parser.parse(yaml).routes();

        assertThat(routes.get("smart-ab").abSplit().orElseThrow().stickiness()).isEqualTo(AbStickiness.KEY);
        assertThat(routes.get("smart-cheap").abSplit()).isEmpty();
    }

    @Test
    void refusesAnAbArmThatIsNotAChainRoute() {
        String yaml = TIER_ROUTES + """
                  - alias: smart-ab
                    strategy: ab
                    arms:
                      - { name: a, route: smart-strong, weight: 1 }
                      - { name: b, route: nowhere, weight: 1 }
                """;

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nowhere");
    }

    @Test
    void anAbArmMayNameAPromptVersion() {
        String yaml = TIER_ROUTES + """
                  - alias: smart-ab
                    strategy: ab
                    arms:
                      - { name: control, route: smart-strong, weight: 1 }
                      - { name: candidate, route: smart-strong, weight: 1, prompt: 3 }
                """;

        var split = parser.parse(yaml).routes().get("smart-ab").abSplit().orElseThrow();

        assertThat(split.arms()).containsExactly(
                new AbArm("control", "smart-strong", 1),
                new AbArm("candidate", "smart-strong", 1, "3"));
    }

    @Test
    void parsesAChainRoutesShadowMirror() {
        String yaml = TIER_ROUTES + """
                  - alias: shadowed
                    chain:
                      - { provider: small, model: small-model }
                    shadow: { route: smart-strong, percent: 10, daily_budget_usd: 2.5, judge: smart-cheap }
                """;

        var shadow = parser.parse(yaml).routes().get("shadowed").shadow().orElseThrow();

        assertThat(shadow).isEqualTo(new ShadowPolicy("smart-strong", 10, new BigDecimal("2.5"), Optional.of("smart-cheap")));
    }

    @Test
    void shadowingIsOffUnlessARouteAsksForIt() {
        assertThat(parser.parse(TIER_ROUTES).routes().get("smart-cheap").shadow()).isEmpty();
    }

    @Test
    void aShadowWithoutABudgetSpendsNothing() {
        String yaml = TIER_ROUTES + """
                  - alias: shadowed
                    chain:
                      - { provider: small, model: small-model }
                    shadow: { route: smart-strong, percent: 10 }
                """;

        var shadow = parser.parse(yaml).routes().get("shadowed").shadow().orElseThrow();

        assertThat(shadow.dailyBudgetUsd()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void refusesAShadowOrJudgeRouteThatIsNotAChainRoute() {
        String shadowNowhere = TIER_ROUTES + """
                  - alias: shadowed
                    chain:
                      - { provider: small, model: small-model }
                    shadow: { route: nowhere, percent: 10, daily_budget_usd: 1 }
                """;
        String judgeNowhere = TIER_ROUTES + """
                  - alias: shadowed
                    chain:
                      - { provider: small, model: small-model }
                    shadow: { route: smart-strong, percent: 10, daily_budget_usd: 1, judge: elsewhere }
                """;

        assertThatThrownBy(() -> parser.parse(shadowNowhere)).hasMessageContaining("nowhere");
        assertThatThrownBy(() -> parser.parse(judgeNowhere)).hasMessageContaining("elsewhere");
    }

    @Test
    void refusesAShadowPercentAboveHundred() {
        String yaml = TIER_ROUTES + """
                  - alias: shadowed
                    chain:
                      - { provider: small, model: small-model }
                    shadow: { route: smart-strong, percent: 150, daily_budget_usd: 1 }
                """;

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("shadowed");
    }

    @Test
    void refusesAnUnknownAbStickiness() {
        String yaml = TIER_ROUTES + """
                  - alias: smart-ab
                    strategy: ab
                    sticky: moon
                    arms:
                      - { name: a, route: smart-strong, weight: 1 }
                      - { name: b, route: smart-cheap, weight: 1 }
                """;

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("moon");
    }

    @Test
    void refusesAnUnknownRouteStrategy() {
        String yaml = TIER_ROUTES + """
                  - alias: smart
                    strategy: lottery
                    chain: []
                """;

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lottery");
    }

    @Test
    void parsesProviderBaseUrls() {
        String yaml = """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                  mock-fallback:
                    baseUrl: http://localhost:8083
                routes: []
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        assertThat(config.providers()).containsOnlyKeys("mock-primary", "mock-fallback");
        assertThat(config.providers().get("mock-primary").baseUrl()).isEqualTo("http://localhost:8082");
    }

    @Test
    void defaultsProviderTypeToMockAndApiKeyEnvVarToNullWhenNotSpecified() {
        String yaml = """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                routes: []
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        var provider = config.providers().get("mock-primary");
        assertThat(provider.type()).isEqualTo("mock");
        assertThat(provider.apiKeyEnvVar()).isNull();
    }

    @Test
    void parsesProviderTypeAndApiKeyEnvVarForRealProviders() {
        String yaml = """
                providers:
                  groq-main:
                    baseUrl: https://api.groq.com/openai/v1
                    type: groq
                    apiKeyEnvVar: GROQ_API_KEY
                routes: []
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        var provider = config.providers().get("groq-main");
        assertThat(provider.type()).isEqualTo("groq");
        assertThat(provider.apiKeyEnvVar()).isEqualTo("GROQ_API_KEY");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "openrouter, https://openrouter.ai/api/v1, OPENROUTER_API_KEY",
            "mistral, https://api.mistral.ai/v1, MISTRAL_API_KEY",
            "deepseek, https://api.deepseek.com, DEEPSEEK_API_KEY",
            "xai, https://api.x.ai/v1, XAI_API_KEY",
            "together, https://api.together.ai/v1, TOGETHER_API_KEY",
            "groq, https://api.groq.com/openai/v1, GROQ_API_KEY",
            "cohere, https://api.cohere.ai/compatibility/v1, COHERE_API_KEY"})
    void anOpenAiCompatiblePresetNeedsOnlyItsTypeToGetItsBaseUrlAndApiKeyEnvVar(String type, String baseUrl, String apiKeyEnvVar) {
        String yaml = """
                providers:
                  p:
                    type: %s
                routes: []
                """.formatted(type);

        var provider = parser.parse(yaml).providers().get("p");

        assertThat(provider.baseUrl()).isEqualTo(baseUrl);
        assertThat(provider.apiKeyEnvVar()).isEqualTo(apiKeyEnvVar);
    }

    @Test
    void aPresetKeepsAnExplicitBaseUrlAndApiKeyEnvVar() {
        String yaml = """
                providers:
                  p:
                    type: mistral
                    baseUrl: https://eu.example.com/v1
                    apiKeyEnvVar: MY_KEY
                routes: []
                """;

        var provider = parser.parse(yaml).providers().get("p");

        assertThat(provider.baseUrl()).isEqualTo("https://eu.example.com/v1");
        assertThat(provider.apiKeyEnvVar()).isEqualTo("MY_KEY");
    }

    @Test
    void leavesCloudSettingsEmptyForProvidersThatAreNotCloudHosted() {
        String yaml = """
                providers:
                  groq-main:
                    baseUrl: https://api.groq.com/openai/v1
                    type: groq
                routes: []
                """;

        assertThat(parser.parse(yaml).providers().get("groq-main").cloud()).isEqualTo(CloudSettings.NONE);
    }

    @Test
    void parsesABedrockConverseProviderLikeABedrockOne() {
        String yaml = """
                providers:
                  bedrock-llama:
                    type: bedrock-converse
                    region: us-west-2
                routes: []
                """;

        var provider = parser.parse(yaml).providers().get("bedrock-llama");

        assertThat(provider.type()).isEqualTo("bedrock-converse");
        assertThat(provider.baseUrl()).isEqualTo("https://bedrock-runtime.us-west-2.amazonaws.com");
        assertThat(provider.cloud()).isEqualTo(new CloudSettings(
                "us-west-2", null, "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_SESSION_TOKEN", null, null));
    }

    @Test
    void refusesABedrockConverseProviderWithoutARegion() {
        String yaml = """
                providers:
                  bedrock-llama:
                    type: bedrock-converse
                routes: []
                """;

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> parser.parse(yaml))
                .hasMessageContaining("bedrock-llama")
                .hasMessageContaining("region");
    }

    @Test
    void parsesABedrockProvidersRegionAndCredentialEnvVarNamesAndDerivesItsBaseUrl() {
        String yaml = """
                providers:
                  bedrock-us-east:
                    type: bedrock
                    region: us-east-1
                    awsAccessKeyIdEnvVar: BEDROCK_KEY_ID
                    awsSecretAccessKeyEnvVar: BEDROCK_SECRET
                    awsSessionTokenEnvVar: BEDROCK_TOKEN
                routes: []
                """;

        var provider = parser.parse(yaml).providers().get("bedrock-us-east");

        assertThat(provider.type()).isEqualTo("bedrock");
        assertThat(provider.baseUrl()).isEqualTo("https://bedrock-runtime.us-east-1.amazonaws.com");
        assertThat(provider.cloud()).isEqualTo(new CloudSettings("us-east-1", null, "BEDROCK_KEY_ID", "BEDROCK_SECRET", "BEDROCK_TOKEN", null, null));
    }

    @Test
    void parsesABedrockProvidersBatchStorageAndRole() {
        String yaml = """
                providers:
                  bedrock-batch:
                    type: bedrock-converse
                    region: us-east-1
                    batchStorageUri: s3://batch-bucket/aether
                    batchRoleArn: arn:aws:iam::123456789012:role/BatchRole
                  bedrock-plain:
                    type: bedrock
                    region: us-east-1
                routes: []
                """;

        var providers = parser.parse(yaml).providers();

        assertThat(providers.get("bedrock-batch").cloud().batchStorageUri()).isEqualTo("s3://batch-bucket/aether");
        assertThat(providers.get("bedrock-batch").cloud().batchRoleArn()).isEqualTo("arn:aws:iam::123456789012:role/BatchRole");
        assertThat(providers.get("bedrock-plain").cloud().batchStorageUri()).isNull();
        assertThat(providers.get("bedrock-plain").cloud().batchRoleArn()).isNull();
    }

    @Test
    void defaultsBedrockCredentialEnvVarNamesToTheStandardAwsOnes() {
        String yaml = """
                providers:
                  bedrock-eu:
                    type: bedrock
                    region: eu-west-1
                routes: []
                """;

        var cloud = parser.parse(yaml).providers().get("bedrock-eu").cloud();

        assertThat(cloud.awsAccessKeyIdEnvVar()).isEqualTo("AWS_ACCESS_KEY_ID");
        assertThat(cloud.awsSecretAccessKeyEnvVar()).isEqualTo("AWS_SECRET_ACCESS_KEY");
        assertThat(cloud.awsSessionTokenEnvVar()).isEqualTo("AWS_SESSION_TOKEN");
    }

    @Test
    void keepsAnExplicitBaseUrlForACloudProvider() {
        String yaml = """
                providers:
                  bedrock-vpc:
                    type: bedrock
                    region: us-east-1
                    baseUrl: https://vpce-0abc.bedrock-runtime.us-east-1.vpce.amazonaws.com
                routes: []
                """;

        assertThat(parser.parse(yaml).providers().get("bedrock-vpc").baseUrl())
                .isEqualTo("https://vpce-0abc.bedrock-runtime.us-east-1.vpce.amazonaws.com");
    }

    @Test
    void parsesAVertexProvidersProjectRegionAndServiceAccountEnvVarAndDerivesItsBaseUrl() {
        String yaml = """
                providers:
                  vertex-us-east5:
                    type: vertex
                    region: us-east5
                    project: acme-prod
                    serviceAccountEnvVar: VERTEX_SA_JSON
                routes: []
                """;

        var provider = parser.parse(yaml).providers().get("vertex-us-east5");

        assertThat(provider.baseUrl()).isEqualTo("https://us-east5-aiplatform.googleapis.com");
        assertThat(provider.cloud()).isEqualTo(new CloudSettings("us-east5", "acme-prod", null, null, null, "VERTEX_SA_JSON", "anthropic"));
    }

    @Test
    void readsTheBatchBucketOfAVertexProvider() {
        String yaml = """
                providers:
                  vertex-gemini:
                    type: vertex
                    region: us-central1
                    project: acme-prod
                    publisher: google
                    batchBucket: acme-batches
                routes: []
                """;

        assertThat(parser.parse(yaml).providers().get("vertex-gemini").cloud().batchBucket()).isEqualTo("acme-batches");
    }

    @Test
    void readsTheGooglePublisherOfAVertexProvider() {
        String yaml = """
                providers:
                  vertex-gemini:
                    type: vertex
                    region: us-central1
                    project: acme-prod
                    publisher: google
                routes: []
                """;

        assertThat(parser.parse(yaml).providers().get("vertex-gemini").cloud().publisher()).isEqualTo("google");
    }

    @Test
    void rejectsAVertexPublisherOtherThanAnthropicOrGoogle() {
        String yaml = """
                providers:
                  vertex-meta:
                    type: vertex
                    region: us-central1
                    project: acme-prod
                    publisher: meta
                routes: []
                """;

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("vertex-meta")
                .hasMessageContaining("publisher");
    }

    @Test
    void usesTheUnprefixedVertexHostForTheGlobalRegion() {
        String yaml = """
                providers:
                  vertex-global:
                    type: vertex
                    region: global
                    project: acme-prod
                    serviceAccountEnvVar: VERTEX_SA_JSON
                routes: []
                """;

        assertThat(parser.parse(yaml).providers().get("vertex-global").baseUrl()).isEqualTo("https://aiplatform.googleapis.com");
    }

    @Test
    void rejectsACloudProviderWithoutARegion() {
        String yaml = """
                providers:
                  bedrock-nowhere:
                    type: bedrock
                routes: []
                """;

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bedrock-nowhere")
                .hasMessageContaining("region");
    }

    @Test
    void rejectsAVertexProviderWithoutAProject() {
        String yaml = """
                providers:
                  vertex-orphan:
                    type: vertex
                    region: us-east5
                    serviceAccountEnvVar: VERTEX_SA_JSON
                routes: []
                """;

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("vertex-orphan")
                .hasMessageContaining("project");
    }

    @Test
    void parsesARouteWithAWeightedChainAndAnUnweightedFallback() {
        String yaml = """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                  mock-fallback:
                    baseUrl: http://localhost:8083
                routes:
                  - alias: fast-chat
                    chain:
                      - provider: mock-primary
                        model: mock
                        weight: 100
                      - provider: mock-fallback
                        model: mock
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        assertThat(config.routes()).containsOnlyKeys("fast-chat");
        var route = config.routes().get("fast-chat");
        assertThat(route.chain()).hasSize(2);
        assertThat(route.chain().get(0).provider()).isEqualTo("mock-primary");
        assertThat(route.chain().get(0).weight()).isEqualTo(100);
        assertThat(route.chain().get(1).provider()).isEqualTo("mock-fallback");
        assertThat(route.chain().get(1).weight()).isNull();
    }

    @Test
    void parsesMultipleRoutes() {
        String yaml = """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                routes:
                  - alias: fast-chat
                    chain:
                      - provider: mock-primary
                        model: mock
                        weight: 100
                  - alias: creative-chat
                    chain:
                      - provider: mock-primary
                        model: mock
                        weight: 100
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        assertThat(config.routes()).containsOnlyKeys("fast-chat", "creative-chat");
    }

    @Test
    void parsesAPerRouteCacheBlock() {
        String yaml = """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                routes:
                  - alias: fast-chat
                    chain:
                      - provider: mock-primary
                        model: mock
                        weight: 100
                    cache:
                      enabled: true
                      threshold: 0.94
                      ttl: 6h
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        var cache = config.routes().get("fast-chat").cache();
        assertThat(cache.enabled()).isTrue();
        assertThat(cache.threshold()).hasValue(0.94);
        assertThat(cache.ttl()).isEqualTo(Duration.ofHours(6));
    }

    @Test
    void aCacheBlockWithoutAThresholdLeavesItUnsetSoTheGlobalDefaultApplies() {
        String yaml = """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                routes:
                  - alias: fast-chat
                    chain:
                      - provider: mock-primary
                        model: mock
                        weight: 100
                    cache:
                      enabled: true
                      ttl: 6h
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        assertThat(config.routes().get("fast-chat").cache().threshold()).isEmpty();
    }

    @Test
    void aCacheBlockCanTurnSemanticMatchingOffForExactOnlyCaching() {
        String yaml = """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                routes:
                  - alias: fast-chat
                    chain:
                      - provider: mock-primary
                        model: mock
                        weight: 100
                    cache:
                      enabled: true
                      semantic: false
                      ttl: 6h
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        assertThat(config.routes().get("fast-chat").cache().semantic()).isFalse();
    }

    @Test
    void aCacheBlockCanOptInToTemplateAwareCaching() {
        String yaml = """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                routes:
                  - alias: fast-chat
                    chain:
                      - provider: mock-primary
                        model: mock
                        weight: 100
                    cache:
                      enabled: true
                      template: true
                      ttl: 6h
                  - alias: plain
                    chain:
                      - provider: mock-primary
                        model: mock
                        weight: 100
                    cache:
                      enabled: true
                      ttl: 6h
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        assertThat(config.routes().get("fast-chat").cache().template()).isTrue();
        assertThat(config.routes().get("plain").cache().template()).isFalse();
    }

    @Test
    void semanticMatchingStaysOnWhenTheCacheBlockDoesNotMentionIt() {
        String yaml = """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                routes:
                  - alias: fast-chat
                    chain:
                      - provider: mock-primary
                        model: mock
                        weight: 100
                    cache:
                      enabled: true
                      threshold: 0.94
                      ttl: 6h
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        assertThat(config.routes().get("fast-chat").cache().semantic()).isTrue();
    }

    @Test
    void aRouteWithNoCacheBlockDefaultsToDisabled() {
        String yaml = """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                routes:
                  - alias: fast-chat
                    chain:
                      - provider: mock-primary
                        model: mock
                        weight: 100
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        assertThat(config.routes().get("fast-chat").cache().enabled()).isFalse();
    }

    @Test
    void parsesShorthandTtlUnits() {
        String yaml = """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                routes:
                  - alias: fast-chat
                    chain:
                      - provider: mock-primary
                        model: mock
                        weight: 100
                    cache:
                      enabled: true
                      threshold: 0.9
                      ttl: 45m
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        assertThat(config.routes().get("fast-chat").cache().ttl()).isEqualTo(Duration.ofMinutes(45));
    }

    @Test
    void emptyRoutesProducesAnEmptyRouteMapNotAnError() {
        String yaml = """
                providers: {}
                routes: []
                """;

        LoadedRoutingConfig config = parser.parse(yaml);

        assertThat(config.routes()).isEmpty();
        assertThat(config.providers()).isEmpty();
    }

    @Test
    void cloudProvidersUseStaticCredentialsUnlessTheyAskForTheDefaultChain() {
        String yaml = """
                providers:
                  bedrock-static:
                    type: bedrock
                    region: us-east-1
                  bedrock-irsa:
                    type: bedrock-converse
                    region: us-east-1
                    credentials: default
                  vertex-wif:
                    type: vertex
                    region: us-east5
                    project: p
                    credentials: default
                routes: []
                """;

        var providers = parser.parse(yaml).providers();

        assertThat(providers.get("bedrock-static").cloud().credentials()).isEqualTo("static");
        assertThat(providers.get("bedrock-irsa").cloud().credentials()).isEqualTo("default");
        assertThat(providers.get("vertex-wif").cloud().credentials()).isEqualTo("default");
    }

    @Test
    void refusesAnUnknownCredentialsMode() {
        String yaml = """
                providers:
                  bedrock-x:
                    type: bedrock
                    region: us-east-1
                    credentials: magic
                routes: []
                """;

        assertThatThrownBy(() -> parser.parse(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("credentials")
                .hasMessageContaining("magic");
    }

    private static String verifiedCacheYaml(String verify) {
        return """
                providers:
                  mock-primary:
                    baseUrl: http://localhost:8082
                routes:
                  - alias: judge
                    chain:
                      - provider: mock-primary
                        model: tiny
                  - alias: fast-chat
                    chain:
                      - provider: mock-primary
                        model: mock
                    cache:
                      enabled: true
                """ + verify;
    }

    @Test
    void aCacheBlockCanAskAJudgeRouteToVerifySemanticMatches() {
        LoadedRoutingConfig config = parser.parse(verifiedCacheYaml("""
                      verify:
                        route: judge
                        timeoutMs: 1500
                """));

        var verify = config.routes().get("fast-chat").cache().verify().orElseThrow();
        assertThat(verify.route()).isEqualTo("judge");
        assertThat(verify.timeout()).isEqualTo(Duration.ofMillis(1500));
    }

    @Test
    void semanticMatchesAreServedUnverifiedWhenTheCacheBlockNamesNoJudge() {
        assertThat(parser.parse(verifiedCacheYaml("")).routes().get("fast-chat").cache().verify()).isEmpty();
    }

    @Test
    void aJudgeWithoutATimeoutGetsTheDefault() {
        var verify = parser.parse(verifiedCacheYaml("""
                      verify:
                        route: judge
                """)).routes().get("fast-chat").cache().verify().orElseThrow();

        assertThat(verify.timeout()).isEqualTo(Duration.ofMillis(2000));
    }

    @Test
    void aJudgeRouteMustBeAChainRouteDefinedInTheFile() {
        assertThatThrownBy(() -> parser.parse(verifiedCacheYaml("""
                      verify:
                        route: nowhere
                """))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("nowhere");
        assertThatThrownBy(() -> parser.parse(verifiedCacheYaml("""
                      verify: {}
                """))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("verify.route");
    }

    @Test
    void verifyingNeedsSemanticMatching() {
        assertThatThrownBy(() -> parser.parse(verifiedCacheYaml("""
                      semantic: false
                      verify:
                        route: judge
                """))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("semantic");
    }
}
