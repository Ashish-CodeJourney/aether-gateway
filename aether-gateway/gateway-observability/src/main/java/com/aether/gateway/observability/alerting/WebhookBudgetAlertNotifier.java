package com.aether.gateway.observability.alerting;

import com.aether.gateway.core.domain.BudgetAlert;
import com.aether.gateway.core.port.BudgetAlertNotifierPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

public class WebhookBudgetAlertNotifier implements BudgetAlertNotifierPort {

    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private static final Logger log = LoggerFactory.getLogger(WebhookBudgetAlertNotifier.class);

    private final List<WebhookTarget> targets;
    private final WebhookTransport transport;
    private final int maxAttempts;
    private final Duration baseBackoff;
    private final Sleeper sleeper;

    public WebhookBudgetAlertNotifier(
            List<WebhookTarget> targets, WebhookTransport transport, Consumer<URI> urlSafetyCheck,
            int maxAttempts, Duration baseBackoff, Sleeper sleeper) {
        targets.forEach(target -> urlSafetyCheck.accept(target.url()));
        this.targets = List.copyOf(targets);
        this.transport = transport;
        this.maxAttempts = maxAttempts;
        this.baseBackoff = baseBackoff;
        this.sleeper = sleeper;
    }

    @Override
    public boolean deliver(BudgetAlert alert) {
        return deliver(format -> BudgetAlertPayloads.render(alert, format),
                "budget alert " + alert.id() + " for key " + alert.keyId());
    }

    /** Issue #116: the same targets, retries and backoff for any other alert (spend anomalies). */
    boolean deliver(java.util.function.Function<WebhookTarget.Format, String> render, String description) {
        return targets.stream()
                .map(target -> deliverTo(target, render.apply(target.format()), description))
                .reduce(true, Boolean::logicalAnd);
    }

    private boolean deliverTo(WebhookTarget target, String body, String description) {
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (attemptOnce(target, body)) {
                return true;
            }
            if (attempt < maxAttempts && !backoff(attempt)) {
                return false;
            }
        }
        log.warn("{} not delivered to {} after {} attempts", description, target.url().getHost(), maxAttempts);
        return false;
    }

    private boolean attemptOnce(WebhookTarget target, String body) {
        try {
            int status = transport.post(target.url(), body);
            return status >= 200 && status < 300;
        } catch (IOException | RuntimeException e) {
            log.debug("budget alert webhook attempt to {} failed", target.url().getHost(), e);
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private boolean backoff(int attempt) {
        try {
            sleeper.sleep(baseBackoff.multipliedBy(1L << (attempt - 1)));
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
