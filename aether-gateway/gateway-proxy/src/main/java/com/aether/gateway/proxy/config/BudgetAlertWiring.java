package com.aether.gateway.proxy.config;

import com.aether.gateway.observability.alerting.WebhookTarget;
import com.aether.gateway.router.routing.ProviderBaseUrlValidator;
import com.aether.gateway.router.routing.SsrfProtectionException;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

final class BudgetAlertWiring {

    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");

    private BudgetAlertWiring() {
    }

    static List<WebhookTarget> targets(String genericUrls, String slackUrls) {
        return Stream.concat(
                        split(genericUrls).map(url -> new WebhookTarget(URI.create(url), WebhookTarget.Format.GENERIC)),
                        split(slackUrls).map(url -> new WebhookTarget(URI.create(url), WebhookTarget.Format.SLACK)))
                .toList();
    }

    static List<Integer> thresholds(String csv) {
        return split(csv).map(Integer::parseInt).toList();
    }

    static Consumer<URI> ssrfCheck() {
        var validator = new ProviderBaseUrlValidator();
        return url -> {
            if (url.getScheme() == null || !ALLOWED_SCHEMES.contains(url.getScheme().toLowerCase())) {
                throw new SsrfProtectionException("Budget alert webhook must use http or https: " + url);
            }
            validator.validate("budget-alert-webhook", url.toString());
        };
    }

    private static Stream<String> split(String csv) {
        return csv == null ? Stream.empty() : Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty());
    }
}
