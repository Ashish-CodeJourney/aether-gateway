package com.aether.gateway.proxy.config;

import com.aether.gateway.proxy.web.ExchangeEnd;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Ends the requests that a gateway which stops has not answered in time. */
@Configuration(proxyBeanMethods = false)
public class CutExchangesConfig {

    /** After the time to answer what is open, and before the web server closes its connections. */
    static final int CLOSING_PHASE = WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE + 512;

    /** After the web server has stopped, and before the quota these requests hold is given back. */
    static final int CUT_PHASE = WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE - 512;

    @Bean
    SmartLifecycle exchangesBeforeTheWebServerStops(ExchangeEnd.Filter exchanges) {
        return new ShutdownStep(CLOSING_PHASE, exchanges::webServerStops);
    }

    /** Begins before the web server does. */
    @Bean
    SmartLifecycle exchangesOnceTheWebServerHasStopped(ExchangeEnd.Filter exchanges) {
        return new ShutdownStep(CUT_PHASE, exchanges::webServerStarts, exchanges::endAll);
    }
}
