package com.aether.gateway.proxy.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import com.aether.gateway.core.domain.credentials.SecretScrubber;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class SecretScrubbingLogTest {

    @Test
    void theGatewaysLogConfigurationRedactsKeysInMessagesAndStackTraces() throws Exception {
        LoggerContext context = new LoggerContext();
        context.setMDCAdapter(new ch.qos.logback.classic.util.LogbackMDCAdapter());
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            configurator.doConfigure(getClass().getResource("/logback-spring.xml"));
            Logger logger = context.getLogger("test");
            logger.warn("calling upstream with key {}", "sk-proj-abcdefghijklmnopqrstuvwxyz012345",
                    new IllegalStateException("401 for Bearer abcdefghijklmnop0123456789"));
            logger.warn("logging an admin key by mistake {}", "aeth_admin_abcdefghijklmnop0123456789");
            context.stop();
        } finally {
            System.setOut(original);
        }

        String output = captured.toString(StandardCharsets.UTF_8);
        assertThat(output)
                .contains("calling upstream with key [REDACTED]")
                .contains("401 for Bearer [REDACTED]")
                .doesNotContain("sk-proj-abcdefghijklmnopqrstuvwxyz012345")
                .doesNotContain("abcdefghijklmnop0123456789")
                .contains("logging an admin key by mistake " + SecretScrubber.REDACTED)
                .doesNotContain("aeth_admin_abcdefghijklmnop0123456789");
    }
}
