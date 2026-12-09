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
        PayloadLimitsStorePort perKey = store.getIfAvailable(() -> PayloadLimitsStorePort.EMPTY);
        return keyId -> keyId == null ? defaults : perKey.find(keyId).orElse(defaults);
    }
}
