package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.PayloadLimits;
import com.aether.gateway.core.port.PayloadLimitsPort;
import com.aether.gateway.core.port.PayloadLimitsStorePort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.Locale;

/**
 * Issue #35: {@code aether.payload-limits.default.*} applies to every key
 * and to anonymous traffic; limits an operator stored for a key through
 * {@code PUT /admin/api-keys/{id}/payload-limits} replace the default for that key.
 */
@Configuration(proxyBeanMethods = false)
public class PayloadLimitsConfig {

    /** No key's {@code max_messages} may go above this, whatever an operator stores. */
    public static final int DEFAULT_HARD_MAX_MESSAGES = 1000;

    record Entry(Integer maxToolResultBytes, Integer maxMessages, String action, Integer keepRecentTurns, Long maxImageBytes) {

        PayloadLimits toLimits() {
            PayloadLimits.OverLimitAction parsed = action == null
                    ? PayloadLimits.OverLimitAction.REJECT
                    : PayloadLimits.OverLimitAction.valueOf(action.trim().toUpperCase(Locale.ROOT));
            return new PayloadLimits(maxToolResultBytes, maxMessages, parsed, keepRecentTurns == null ? 0 : keepRecentTurns, maxImageBytes);
        }
    }

    @Bean
    public PayloadLimitsPort payloadLimitsPort(Environment environment, ObjectProvider<PayloadLimitsStorePort> store) {
        PayloadLimits defaults = Binder.get(environment).bind("aether.payload-limits.default", Entry.class)
                .map(Entry::toLimits)
                .orElse(PayloadLimits.NONE);
        int hardMaxMessages = environment.getProperty("aether.payload-limits.hard-max-messages", Integer.class, DEFAULT_HARD_MAX_MESSAGES);
        if (hardMaxMessages < 1) {
            throw new IllegalArgumentException("aether.payload-limits.hard-max-messages must be at least 1");
        }
        PayloadLimitsStorePort perKey = store.getIfAvailable(() -> PayloadLimitsStorePort.EMPTY);
        PayloadLimits cappedDefaults = defaults.cappedAt(hardMaxMessages);
        return keyId -> keyId == null ? cappedDefaults : perKey.find(keyId).map(limits -> limits.cappedAt(hardMaxMessages)).orElse(cappedDefaults);
    }
}
