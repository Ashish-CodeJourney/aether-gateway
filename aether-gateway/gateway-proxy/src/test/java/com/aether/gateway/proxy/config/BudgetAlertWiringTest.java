package com.aether.gateway.proxy.config;

import com.aether.gateway.observability.alerting.WebhookTarget;
import com.aether.gateway.router.routing.SsrfProtectionException;
import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BudgetAlertWiringTest {

    @Test
    void parsesGenericAndSlackWebhookListsIntoTargets() {
        var targets = BudgetAlertWiring.targets(" https://a.example.com/h , https://b.example.com/h", "https://hooks.slack.com/x");

        assertThat(targets).containsExactly(
                new WebhookTarget(URI.create("https://a.example.com/h"), WebhookTarget.Format.GENERIC),
                new WebhookTarget(URI.create("https://b.example.com/h"), WebhookTarget.Format.GENERIC),
                new WebhookTarget(URI.create("https://hooks.slack.com/x"), WebhookTarget.Format.SLACK));
    }

    @Test
    void blankListsMeanNoTargets() {
        assertThat(BudgetAlertWiring.targets("", " ")).isEmpty();
    }

    @Test
    void parsesThresholdPercentages() {
        assertThat(BudgetAlertWiring.thresholds("80, 50,100")).containsExactly(80, 50, 100);
    }

    @Test
    void webhookUrlsResolvingToPrivateAddressesAreRejectedBySsrfProtection() {
        assertThatThrownBy(() -> BudgetAlertWiring.ssrfCheck().accept(URI.create("http://127.0.0.1:8080/hook")))
                .isInstanceOf(SsrfProtectionException.class);
        assertThatThrownBy(() -> BudgetAlertWiring.ssrfCheck().accept(URI.create("http://169.254.169.254/latest")))
                .isInstanceOf(SsrfProtectionException.class);
    }

    @Test
    void nonHttpSchemesAreRejected() {
        assertThatThrownBy(() -> BudgetAlertWiring.ssrfCheck().accept(URI.create("file:///etc/passwd")))
                .isInstanceOf(SsrfProtectionException.class);
    }
}
