package com.aether.gateway.proxy.logging;

import ch.qos.logback.classic.spi.IThrowableProxy;
import com.aether.gateway.core.domain.credentials.SecretScrubber;
import org.springframework.boot.logging.logback.ExtendedWhitespaceThrowableProxyConverter;

/** Issue #115: stack traces with key-shaped strings redacted from exception messages; registered as {@code %wEx}. */
public class ScrubbedThrowableConverter extends ExtendedWhitespaceThrowableProxyConverter {

    @Override
    protected String throwableProxyToString(IThrowableProxy throwableProxy) {
        return SecretScrubber.scrub(super.throwableProxyToString(throwableProxy));
    }
}
