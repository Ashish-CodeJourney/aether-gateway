package com.aether.gateway.proxy.logging;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.aether.gateway.core.domain.credentials.SecretScrubber;

/** Issue #115: the log message with key-shaped strings redacted; registered as {@code %m} in logback-spring.xml. */
public class ScrubbedMessageConverter extends MessageConverter {

    @Override
    public String convert(ILoggingEvent event) {
        return SecretScrubber.scrub(super.convert(event));
    }
}
