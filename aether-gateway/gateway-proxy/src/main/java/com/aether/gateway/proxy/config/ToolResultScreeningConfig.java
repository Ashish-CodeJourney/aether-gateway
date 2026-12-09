package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.injection.ClassifierFailMode;
import com.aether.gateway.core.domain.injection.ClassifierInjectionDetector;
import com.aether.gateway.core.domain.injection.HeuristicInjectionDetector;
import com.aether.gateway.core.domain.injection.InjectionMode;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PromptInjectionDetectorPort;
import com.aether.gateway.core.port.ToolResultPolicyLookupPort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.time.Duration;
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

    /**
     * The heuristic detector, optionally backed by a model classifier: set
     * {@code aether.tool-screening.classifier.model} to a route alias, with
     * {@code .timeout} (default 2s) and {@code .fail-mode} (open | closed, default open).
     */
    @Bean
    @ConditionalOnMissingBean
    public PromptInjectionDetectorPort promptInjectionDetectorPort(
            Environment environment, ObjectProvider<ChatCompletionUseCase> chat, ObjectProvider<MetricsPort> metrics) {
        Binder binder = Binder.get(environment);
        HeuristicInjectionDetector heuristic = new HeuristicInjectionDetector();
        return java.util.Optional.of(binder.bind("aether.tool-screening.classifier.model", String.class).orElse(""))
                .filter(model -> !model.isBlank())
                .<PromptInjectionDetectorPort>map(model -> new ClassifierInjectionDetector(
                        heuristic,
                        new ModelInjectionClassifier(chat.getObject(), model),
                        binder.bind("aether.tool-screening.classifier.timeout", Duration.class).orElse(Duration.ofSeconds(2)),
                        binder.bind("aether.tool-screening.classifier.fail-mode", String.class)
                                .map(ClassifierFailMode::parse).orElse(ClassifierFailMode.OPEN),
                        outcome -> metrics.ifAvailable(port -> port.recordToolResultClassifier(outcome))))
                .orElse(heuristic);
    }
}
