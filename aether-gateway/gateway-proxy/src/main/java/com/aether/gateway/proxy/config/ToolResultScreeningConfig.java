package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.injection.HeuristicInjectionDetector;
import com.aether.gateway.core.domain.injection.InjectionMode;
import com.aether.gateway.core.port.PromptInjectionDetectorPort;
import com.aether.gateway.core.port.ToolResultPolicyLookupPort;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Issue #31: {@code aether.tool-screening.default-mode} (off | flag | strip | block) applies to
 * every key; {@code aether.tool-screening.keys.<key-id>} overrides it for one key.
 */
@Configuration(proxyBeanMethods = false)
public class ToolResultScreeningConfig {

    @Bean
    public ToolResultPolicyLookupPort toolResultPolicyLookupPort(Environment environment) {
        Binder binder = Binder.get(environment);
        InjectionMode defaultMode = binder.bind("aether.tool-screening.default-mode", String.class)
                .map(InjectionMode::parse)
                .orElse(InjectionMode.OFF);
        Map<String, InjectionMode> perKey = binder.bind("aether.tool-screening.keys", Bindable.mapOf(String.class, String.class))
                .orElse(Map.of())
                .entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> InjectionMode.parse(entry.getValue())));
        return keyId -> perKey.getOrDefault(keyId, defaultMode);
    }

    @Bean
    @ConditionalOnMissingBean
    public PromptInjectionDetectorPort promptInjectionDetectorPort() {
        return new HeuristicInjectionDetector();
    }
}
