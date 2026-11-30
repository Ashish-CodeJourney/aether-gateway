package com.aether.gateway.proxy.config;

import com.aether.gateway.observability.alerting.BudgetForecastService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

public class BudgetAlertScheduler {

    private static final Logger log = LoggerFactory.getLogger(BudgetAlertScheduler.class);

    private final BudgetForecastService service;
    private final boolean enabled;

    public BudgetAlertScheduler(BudgetForecastService service, boolean enabled) {
        this.service = service;
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    @Scheduled(initialDelayString = "${aether.budget-alerts.initial-delay:PT1M}", fixedDelayString = "${aether.budget-alerts.interval:PT5M}")
    public void evaluate() {
        if (!enabled) {
            return;
        }
        int delivered = service.evaluateAlerts();
        if (delivered > 0) {
            log.info("delivered {} budget alert(s)", delivered);
        }
    }
}
