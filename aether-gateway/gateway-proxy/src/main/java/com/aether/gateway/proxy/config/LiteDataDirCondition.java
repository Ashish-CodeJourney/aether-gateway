package com.aether.gateway.proxy.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

public final class LiteDataDirCondition {

    static final String PROPERTY = "aether.lite.data-dir";

    private LiteDataDirCondition() {
    }

    static boolean isConfigured(ConditionContext context) {
        String dataDir = context.getEnvironment().getProperty(PROPERTY);
        return dataDir != null && !dataDir.isBlank();
    }

    public static final class Present implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return isConfigured(context);
        }
    }

    public static final class Absent implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return !isConfigured(context);
        }
    }
}
