package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.PayloadLimits;
import com.aether.gateway.core.port.PayloadLimitsPort;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Issue #35: {@code aether.payload-limits.default.*} applies to every key
 * (and anonymous traffic); {@code aether.payload-limits.keys.<key-id>.*}
 * replaces the default for one key.
 */
@Configuration(proxyBeanMethods = false)
public class PayloadLimitsConfig {

    record Entry(Integer maxToolResultBytes, Integer maxMessages, String action, Integer keepRecentTurns) {

        PayloadLimits toLimits() {
            PayloadLimits.OverLimitAction parsed = action == null
                    ? PayloadLimits.OverLimitAction.REJECT
                    : PayloadLimits.OverLimitAction.valueOf(action.trim().toUpperCase(Locale.ROOT));
            return new PayloadLimits(maxToolResultBytes, maxMessages, parsed, keepRecentTurns == null ? 0 : keepRecentTurns);
        }
    }

    @Bean
    public PayloadLimitsPort payloadLimitsPort(Environment environment) {
        Binder binder = Binder.get(environment);
        PayloadLimits defaults = binder.bind("aether.payload-limits.default", Entry.class)
                .map(Entry::toLimits)
                .orElse(PayloadLimits.NONE);
        Map<String, PayloadLimits> perKey = binder.bind("aether.payload-limits.keys", Bindable.mapOf(String.class, Entry.class))
                .orElse(Map.of())
                .entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> entry.getValue().toLimits()));
        return keyId -> keyId == null ? defaults : perKey.getOrDefault(keyId, defaults);
    }
}
