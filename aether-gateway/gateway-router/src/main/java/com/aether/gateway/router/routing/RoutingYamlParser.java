package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.canary.CanaryMode;
import com.aether.gateway.core.domain.optimise.OptimisationSettings;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderTypeSettings;
import com.aether.gateway.core.domain.experiment.AbArm;
import com.aether.gateway.core.domain.experiment.AbPolicy;
import com.aether.gateway.core.domain.experiment.AbStickiness;
import com.aether.gateway.core.domain.experiment.ShadowPolicy;
import com.aether.gateway.core.domain.tiering.HeuristicTierClassifier;
import com.aether.gateway.core.domain.tiering.ModelTierClassifier;
import com.aether.gateway.core.domain.tiering.TierClassifier;
import com.aether.gateway.core.domain.tiering.TierMode;
import com.aether.gateway.core.domain.tiering.TierPolicy;
import org.yaml.snakeyaml.Yaml;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Parses routing.yaml into domain types.
 * Pure function over a YAML string, no file I/O, so it is unit-testable
 * without touching disk; {@link RoutingPolicyRepository} owns reading
 * the actual file and calling this.
 */
public class RoutingYamlParser {

    private static final long DEFAULT_CLASSIFIER_TIMEOUT_MS = 500;
    private static final long DEFAULT_CACHE_VERIFY_TIMEOUT_MS = 2000;
    /** The tool-definition size above which {@code compact_tool_schemas: true} strips schema annotations. */
    public static final int DEFAULT_COMPACT_TOOL_SCHEMAS_ABOVE_BYTES = 2048;
    private static final List<String> OPTIMISE_STEPS = List.of("output_cap", "whitespace", "dedupe_system", "compact_tool_schemas");

    /** Provider types that authenticate with a single API key a stored credential can supply. */
    private static final Set<String> API_KEY_TYPES = Set.of("openai", "openai-compatible", "anthropic", "gemini", "ollama",
            "openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere", AzureSettings.TYPE);

    public static boolean authenticatesWithApiKey(String type) {
        return API_KEY_TYPES.contains(type);
    }

    private static String credentialsRef(String providerName, String type, Map<String, Object> providerMap) {
        String credentialsRef = (String) providerMap.get("credentialsRef");
        if (credentialsRef == null) {
            return null;
        }
        if (providerMap.containsKey("apiKeyEnvVar")) {
            throw new IllegalArgumentException(
                    "Provider '" + providerName + "' must set either apiKeyEnvVar or credentialsRef, not both");
        }
        boolean apiKeyAuth = API_KEY_TYPES.contains(type)
                && (!AzureSettings.TYPE.equals(type) || AzureSettings.parse(providerName, type, providerMap).usesApiKey());
        if (!apiKeyAuth) {
            throw new IllegalArgumentException("Provider '" + providerName + "' of type '" + type
                    + "' cannot use credentialsRef: it does not authenticate with an API key");
        }
        return credentialsRef;
    }

    /**
     * Everything this parser refuses is a
     * {@link RoutingConfigurationException}, so a reload answers 400
     * with the reason whichever rule the file broke.
     */
    public LoadedRoutingConfig parse(String yamlText) {
        return parse(yamlText, RoutingPlaceholders.refusingAll());
    }

    /**
     * {@code placeholders} decides whether {@code ${NAME}} in
     * a text setting is resolved (the routing file the gateway is
     * configured with) or refused (everything else).
     */
    LoadedRoutingConfig parse(String yamlText, RoutingPlaceholders placeholders) {
        try {
            return parseYaml(yamlText, placeholders);
        } catch (RoutingConfigurationException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw new RoutingConfigurationException(e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private LoadedRoutingConfig parseYaml(String yamlText, RoutingPlaceholders placeholders) {
        Yaml yaml = new Yaml();
        Map<String, Object> asWritten = yaml.load(yamlText);
        if (asWritten == null) {
            return new LoadedRoutingConfig(Map.of(), Map.of());
        }
        Map<String, Object> root = placeholders.resolve(asWritten);

        Map<String, ProviderConfig> providers = new LinkedHashMap<>();
        Map<String, Object> providersRaw = (Map<String, Object>) root.getOrDefault("providers", Map.of());
        for (var entry : providersRaw.entrySet()) {
            Map<String, Object> providerMap = entry.getValue() == null ? Map.of() : (Map<String, Object>) entry.getValue();
            String type = (String) providerMap.getOrDefault("type", "mock");
            String credentialsRef = credentialsRef(entry.getKey(), type, providerMap);
            requireSettingsOfType(entry.getKey(), type, providerMap);
            AzureSettings azure = AzureSettings.parse(entry.getKey(), type, providerMap);
            String apiKeyEnvVar = credentialsRef != null || (azure != AzureSettings.NONE && !azure.usesApiKey())
                    ? null
                    : (String) providerMap.getOrDefault("apiKeyEnvVar", defaultApiKeyEnvVar(type, providerMap));
            CloudSettings cloud = CloudProviderDefaults.cloudSettings(entry.getKey(), type, providerMap);
            String baseUrl = AzureSettings.TYPE.equals(type)
                    ? AzureSettings.baseUrl(entry.getKey(), providerMap)
                    : explicitBaseUrl(providerMap).orElseGet(() -> defaultBaseUrl(type, cloud.region()));
            providers.put(entry.getKey(), new ProviderConfig(entry.getKey(), baseUrl, type, apiKeyEnvVar, cloud, credentialsRef, azure,
                    ProviderTimeouts.of(TimeoutsYaml.ofProvider(entry.getKey(), providerMap.get("timeouts")))));
        }

        Map<String, RouteConfig> routes = new LinkedHashMap<>();
        List<Map<String, Object>> routesRaw = (List<Map<String, Object>>) root.getOrDefault("routes", List.of());
        for (Map<String, Object> routeMap : routesRaw) {
            String alias = (String) routeMap.get("alias");
            if (alias == null || alias.isBlank()) {
                throw new RoutingConfigurationException(
                        "Route " + (routesRaw.indexOf(routeMap) + 1) + " in routing.yaml requires 'alias', the model name clients ask for");
            }
            String strategy = (String) routeMap.getOrDefault("strategy", "chain");
            switch (strategy) {
                case "chain" -> routes.put(alias, parseChainRoute(alias, routeMap));
                case "tiered" -> {
                    TimeoutsYaml.refuseOnARouteWithoutAChain(alias, routeMap.get("timeouts"));
                    routes.put(alias, RouteConfig.tiered(alias, parseTierPolicy(alias, routeMap)));
                }
                case "ab" -> {
                    TimeoutsYaml.refuseOnARouteWithoutAChain(alias, routeMap.get("timeouts"));
                    routes.put(alias, RouteConfig.ab(alias, parseAbPolicy(alias, routeMap)));
                }
                default -> throw new IllegalArgumentException(
                        "Route '" + alias + "' has unknown strategy '" + strategy + "' (expected 'chain', 'tiered' or 'ab')");
            }
        }
        routes.values().forEach(route -> requireDeclaredProviders(route, providers.keySet()));
        routes.values().forEach(route -> route.tiering().ifPresent(policy -> {
            requireChainRoute(routes, route.alias(), policy.cheapAlias());
            requireChainRoute(routes, route.alias(), policy.strongAlias());
            if (policy.classifier() instanceof ModelTierClassifier model) {
                requireChainRoute(routes, route.alias(), model.route());
            }
        }));
        routes.values().forEach(route -> route.cache().verify().ifPresent(verify ->
                requireChainRoute(routes, route.alias(), verify.route())));
        routes.values().forEach(route -> route.abSplit().ifPresent(policy ->
                policy.arms().forEach(arm -> requireChainRoute(routes, route.alias(), arm.routeAlias()))));
        routes.values().forEach(route -> route.shadow().ifPresent(policy -> {
            requireChainRoute(routes, route.alias(), policy.candidateRoute());
            policy.judgeRoute().ifPresent(judge -> requireChainRoute(routes, route.alias(), judge));
        }));

        providers.replaceAll((name, provider) -> provider.withTimeouts(
                provider.timeouts().servingRoutes(routes.values().stream()
                        .filter(route -> route.chain().stream().anyMatch(member -> name.equals(member.provider())))
                        .map(RouteConfig::timeouts)
                        .toList())));

        return new LoadedRoutingConfig(providers, routes);
    }

    @SuppressWarnings("unchecked")
    private RouteConfig parseChainRoute(String alias, Map<String, Object> routeMap) {
        List<Map<String, Object>> chainRaw = (List<Map<String, Object>>) routeMap.getOrDefault("chain", List.of());
        List<ChainMember> chain = chainRaw.stream()
                .map(m -> new ChainMember(
                        requiredOfChainMember(alias, chainRaw.indexOf(m) + 1, m, "provider"),
                        requiredOfChainMember(alias, chainRaw.indexOf(m) + 1, m, "model"),
                        (Integer) m.get("weight")))
                .toList();
        RouteCacheConfig cacheConfig = parseCacheConfig(alias, (Map<String, Object>) routeMap.get("cache"));
        return new RouteConfig(alias, chain, cacheConfig)
                .withOptimise(parseOptimise(alias, (Map<String, Object>) routeMap.get("optimise")))
                .withCanary(parseCanary(alias, routeMap.get("canary")))
                .withShadow(parseShadow(alias, (Map<String, Object>) routeMap.get("shadow")))
                .withTimeouts(TimeoutsYaml.ofRoute(alias, routeMap.get("timeouts")));
    }

    /** A chain route's optional {@code shadow: {route, percent, daily_budget_usd, judge}}; absent means off. */
    private static Optional<ShadowPolicy> parseShadow(String alias, Map<String, Object> raw) {
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new ShadowPolicy(
                    (String) raw.get("route"),
                    ((Number) raw.getOrDefault("percent", 0)).doubleValue(),
                    new BigDecimal(String.valueOf(raw.getOrDefault("daily_budget_usd", "0"))),
                    Optional.ofNullable((String) raw.get("judge"))));
        } catch (IllegalArgumentException | ClassCastException e) {
            throw new IllegalArgumentException("Route '" + alias + "' has an invalid shadow block: " + e.getMessage(), e);
        }
    }

    /** {@code canary: off|flag|block}; YAML reads a bare {@code on}/{@code off} as a boolean, so true means flag. */
    private static CanaryMode parseCanary(String alias, Object raw) {
        return switch (raw) {
            case null -> CanaryMode.OFF;
            case Boolean enabled -> enabled ? CanaryMode.FLAG : CanaryMode.OFF;
            default -> {
                try {
                    yield CanaryMode.parse(String.valueOf(raw));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Route '" + alias + "': " + e.getMessage(), e);
                }
            }
        };
    }

    /** A route's optional {@code optimise:} block; absent, or any step left out, means off. */
    private static OptimisationSettings parseOptimise(String alias, Map<String, Object> raw) {
        if (raw == null) {
            return OptimisationSettings.OFF;
        }
        raw.keySet().stream().filter(step -> !OPTIMISE_STEPS.contains(step)).findFirst().ifPresent(step -> {
            throw new IllegalArgumentException("Route '" + alias + "' has unknown optimise step '" + step
                    + "' (expected one of " + OPTIMISE_STEPS + ")");
        });
        Object compact = raw.get("compact_tool_schemas");
        Integer compactAbove = switch (compact) {
            case null -> null;
            case Boolean enabled -> enabled ? DEFAULT_COMPACT_TOOL_SCHEMAS_ABOVE_BYTES : null;
            case Number bytes -> bytes.intValue();
            default -> throw new IllegalArgumentException(
                    "Route '" + alias + "' optimise.compact_tool_schemas must be true, false or a size in bytes");
        };
        Number outputCap = (Number) raw.get("output_cap");
        return new OptimisationSettings(outputCap == null ? null : outputCap.intValue(),
                Boolean.TRUE.equals(raw.get("whitespace")), Boolean.TRUE.equals(raw.get("dedupe_system")), compactAbove);
    }

    /** {@code strategy: tiered} with {@code tiers: {cheap, strong}}, optional {@code mode} and {@code classifier}. */
    @SuppressWarnings("unchecked")
    private TierPolicy parseTierPolicy(String alias, Map<String, Object> routeMap) {
        Map<String, Object> tiers = (Map<String, Object>) routeMap.get("tiers");
        if (tiers == null || tiers.get("cheap") == null || tiers.get("strong") == null) {
            throw new IllegalArgumentException("Tiered route '" + alias + "' needs tiers.cheap and tiers.strong");
        }
        String mode = (String) routeMap.getOrDefault("mode", "active");
        TierMode tierMode = switch (mode) {
            case "active" -> TierMode.ACTIVE;
            case "shadow" -> TierMode.SHADOW;
            default -> throw new IllegalArgumentException(
                    "Tiered route '" + alias + "' has unknown mode '" + mode + "' (expected 'active' or 'shadow')");
        };
        return new TierPolicy((String) tiers.get("cheap"), (String) tiers.get("strong"), tierMode,
                parseClassifier(alias, (Map<String, Object>) routeMap.get("classifier")));
    }

    private TierClassifier parseClassifier(String alias, Map<String, Object> classifierRaw) {
        if (classifierRaw == null) {
            return HeuristicTierClassifier.defaults();
        }
        String type = (String) classifierRaw.getOrDefault("type", "heuristic");
        return switch (type) {
            case "heuristic" -> new HeuristicTierClassifier(
                    ((Number) classifierRaw.getOrDefault("maxPromptChars", HeuristicTierClassifier.DEFAULT_MAX_PROMPT_CHARS)).intValue(),
                    ((Number) classifierRaw.getOrDefault("maxMessages", HeuristicTierClassifier.DEFAULT_MAX_MESSAGES)).intValue());
            case "model" -> parseModelClassifier(alias, classifierRaw);
            default -> throw new IllegalArgumentException(
                    "Tiered route '" + alias + "' has unknown classifier type '" + type + "' (expected 'heuristic' or 'model')");
        };
    }

    private static ModelTierClassifier parseModelClassifier(String alias, Map<String, Object> classifierRaw) {
        String route = (String) classifierRaw.get("route");
        if (route == null || route.isBlank()) {
            throw new IllegalArgumentException("Tiered route '" + alias + "' has a model classifier without classifier.route");
        }
        long timeoutMs = ((Number) classifierRaw.getOrDefault("timeoutMs", DEFAULT_CLASSIFIER_TIMEOUT_MS)).longValue();
        return ModelTierClassifier.unbound(route, Duration.ofMillis(timeoutMs));
    }

    /** {@code strategy: ab} with two or more weighted {@code arms} and optional {@code sticky: key|session}. */
    @SuppressWarnings("unchecked")
    private AbPolicy parseAbPolicy(String alias, Map<String, Object> routeMap) {
        List<Map<String, Object>> armsRaw = (List<Map<String, Object>>) routeMap.getOrDefault("arms", List.of());
        List<AbArm> arms = armsRaw.stream()
                .map(arm -> new AbArm((String) arm.get("name"), (String) arm.get("route"),
                        ((Number) arm.getOrDefault("weight", 1)).intValue(),
                        arm.get("prompt") == null ? null : String.valueOf(arm.get("prompt"))))
                .toList();
        String sticky = (String) routeMap.getOrDefault("sticky", "key");
        AbStickiness stickiness = switch (sticky) {
            case "key" -> AbStickiness.KEY;
            case "session" -> AbStickiness.SESSION;
            default -> throw new IllegalArgumentException(
                    "A/B route '" + alias + "' has unknown sticky '" + sticky + "' (expected 'key' or 'session')");
        };
        try {
            return new AbPolicy(arms, stickiness);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("A/B route '" + alias + "': " + e.getMessage(), e);
        }
    }

    private static void requireChainRoute(Map<String, RouteConfig> routes, String parentAlias, String childAlias) {
        RouteConfig child = routes.get(childAlias);
        if (child == null || !child.isChainRoute()) {
            throw new IllegalArgumentException(
                    "Route '" + parentAlias + "' refers to '" + childAlias + "', which is not a chain route in routing.yaml");
        }
    }

    /** routing.yaml's optional per-route {@code cache:} block. Absent means disabled. */
    @SuppressWarnings("unchecked")
    private RouteCacheConfig parseCacheConfig(String alias, Map<String, Object> cacheRaw) {
        if (cacheRaw == null) {
            return RouteCacheConfig.DISABLED;
        }
        boolean enabled = Boolean.TRUE.equals(cacheRaw.getOrDefault("enabled", Boolean.FALSE));
        Number thresholdRaw = (Number) cacheRaw.get("threshold");
        OptionalDouble threshold = thresholdRaw == null ? OptionalDouble.empty() : OptionalDouble.of(thresholdRaw.doubleValue());
        Duration ttl = parseDuration((String) cacheRaw.getOrDefault("ttl", "6h"));
        boolean semantic = !Boolean.FALSE.equals(cacheRaw.getOrDefault("semantic", Boolean.TRUE));
        Optional<RouteCacheConfig.Verify> verify = parseCacheVerify(alias, (Map<String, Object>) cacheRaw.get("verify"));
        if (verify.isPresent() && !semantic) {
            throw new IllegalArgumentException("Route '" + alias + "' verifies cache matches but has semantic: false; only semantic matches are verified");
        }
        boolean template = Boolean.TRUE.equals(cacheRaw.getOrDefault("template", Boolean.FALSE));
        return new RouteCacheConfig(enabled, threshold, ttl, semantic, template, verify);
    }

    /** {@code cache.verify: {route, timeoutMs}} names the judge route that confirms semantic near-matches. */
    private static Optional<RouteCacheConfig.Verify> parseCacheVerify(String alias, Map<String, Object> verifyRaw) {
        if (verifyRaw == null) {
            return Optional.empty();
        }
        String route = (String) verifyRaw.get("route");
        if (route == null || route.isBlank()) {
            throw new IllegalArgumentException("Route '" + alias + "' has a cache.verify block without cache.verify.route");
        }
        Object timeoutRaw = verifyRaw.getOrDefault("timeoutMs", verifyRaw.getOrDefault("timeout_ms", DEFAULT_CACHE_VERIFY_TIMEOUT_MS));
        return Optional.of(new RouteCacheConfig.Verify(route, Duration.ofMillis(((Number) timeoutRaw).longValue())));
    }

    /** Supports routing.yaml's shorthand duration suffixes (s/m/h/d) as well as full ISO-8601 ("PT6H"). */
    private Duration parseDuration(String value) {
        if (value.startsWith("P") || value.startsWith("p")) {
            return Duration.parse(value);
        }
        char unit = value.charAt(value.length() - 1);
        long amount = Long.parseLong(value.substring(0, value.length() - 1));
        return switch (unit) {
            case 's' -> Duration.ofSeconds(amount);
            case 'm' -> Duration.ofMinutes(amount);
            case 'h' -> Duration.ofHours(amount);
            case 'd' -> Duration.ofDays(amount);
            default -> throw new IllegalArgumentException("Unsupported TTL unit in '" + value + "'");
        };
    }

    // A type with a default base URL reads its key variable only when it
    // calls that address: nothing is assumed about any other one.
    private static String defaultApiKeyEnvVar(String type, Map<String, Object> providerMap) {
        return BuiltInProviderTypes.settingsOf(type)
                .filter(settings -> settings.defaultBaseUrl().isEmpty()
                        || explicitBaseUrl(providerMap).map(settings::isDefaultAddress).orElse(true))
                .flatMap(ProviderTypeSettings::defaultApiKeyEnvVar)
                .orElse(null);
    }

    private static void requireDeclaredProviders(RouteConfig route, Set<String> declared) {
        for (int i = 0; i < route.chain().size(); i++) {
            String provider = route.chain().get(i).provider();
            if (!declared.contains(provider)) {
                throw new RoutingConfigurationException("Route '" + route.alias() + "' chain member " + (i + 1)
                        + " names provider '" + provider + "', which is not declared under 'providers'. Declared providers: "
                        + (declared.isEmpty() ? "none" : declared.stream().sorted().collect(Collectors.joining(", "))));
            }
        }
    }

    private static String defaultBaseUrl(String type, String region) {
        return BuiltInProviderTypes.settingsOf(type)
                .flatMap(ProviderTypeSettings::defaultBaseUrl)
                .orElseGet(() -> CloudProviderDefaults.baseUrl(type, region));
    }

    private static Optional<String> explicitBaseUrl(Map<String, Object> providerMap) {
        return Optional.ofNullable((String) providerMap.get("baseUrl")).filter(baseUrl -> !baseUrl.isBlank());
    }

    /**
     * Checked against the one table the providers guide is
     * printed from. An {@code azure-openai} provider written before
     * {@code resource} and {@code endpoint} existed may still name its
     * address as {@code baseUrl}.
     */
    private static void requireSettingsOfType(String providerName, String type, Map<String, Object> providerMap) {
        if (AzureSettings.TYPE.equals(type) && explicitBaseUrl(providerMap).isPresent()) {
            return;
        }
        BuiltInProviderTypes.settingsOf(type).flatMap(settings -> settings.firstMissing(providerMap)).ifPresent(missing -> {
            String typeName = providerMap.containsKey("type") ? "'" + type + "'" : "'" + type + "' (the default when 'type' is not set)";
            throw new RoutingConfigurationException("Provider '" + providerName + "' of type " + typeName
                    + " requires " + missing.names() + ": " + missing.meaning());
        });
    }

    private static String requiredOfChainMember(String alias, int position, Map<String, Object> member, String key) {
        Object value = member.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            String provider = "model".equals(key) ? " (provider '" + member.get("provider") + "')" : "";
            throw new RoutingConfigurationException(
                    "Route '" + alias + "' chain member " + position + provider + " requires '" + key + "'");
        }
        return String.valueOf(value);
    }
}
