package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.core.port.CustomerBudgetStorePort;
import com.aether.gateway.core.port.CustomerSpendPort;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.IpAllowlistStorePort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.QuotaPort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CancellationException;

/**
 * Authentication and quota admission for a {@code /v1/*} request, with the
 * same policy {@link ChatCompletionController} applies: a recognised key
 * reserves against its own quota; no key, or an unrecognised one (treated
 * identically, so the endpoint is no key oracle), is refused unless
 * anonymous access is enabled, in which case only the per-IP limit
 * applies. Extracted for the embeddings endpoint; the chat controller
 * still carries its own copy until it can be migrated without colliding
 * with in-flight chat-path work.
 */
@Component
public class RequestAdmission {

    public sealed interface Admission {
        record Unmetered() implements Admission {
        }

        record Admitted(ApiKeyContext key, QuotaDecision.Allowed allowed, QuotaHolds.Hold hold) implements Admission {
        }

        /** The request was over before its reservation was made: it holds nothing, and nobody waits for an answer. */
        record GivenUp(ApiKeyContext key) implements Admission {
        }

        /** {@code remainingQuota} is null unless the refusal came from a key's own quota. */
        record Refused(int status, String code, String detail, Long remainingQuota) implements Admission {
        }
    }

    private final ApiKeyLookupPort apiKeyLookupPort;
    private QuotaHolds quotaHolds;
    private final IpRateLimitPort ipRateLimitPort;
    private final boolean allowAnonymous;
    private IpAllowlistStorePort ipAllowlist = IpAllowlistStorePort.EMPTY;
    private MetricsPort metrics;

    public RequestAdmission(
            ApiKeyLookupPort apiKeyLookupPort,
            QuotaPort quotaPort,
            IpRateLimitPort ipRateLimitPort,
            @Value("${aether.security.allow-anonymous:false}") boolean allowAnonymous) {
        this.apiKeyLookupPort = apiKeyLookupPort;
        this.quotaHolds = new QuotaHolds(quotaPort, notCounted -> { });
        this.ipRateLimitPort = ipRateLimitPort;
        this.allowAnonymous = allowAnonymous;
    }


    private com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor spendAnomalyMonitor;

    /** Issue #116: optional; without it no key is ever paused for a spend spike. */
    @Autowired(required = false)
    public void setSpendAnomalyMonitor(com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor spendAnomalyMonitor) {
        this.spendAnomalyMonitor = spendAnomalyMonitor;
    }

    @Autowired(required = false)
    public void setMetrics(MetricsPort metrics) {
        this.metrics = metrics;
    }

    /** What one request will hold, for {@link #admit}. */
    QuotaHolds.Hold open() {
        return quotaHolds.open();
    }

    /** The gateway's one register of reservations, which a shutdown gives back. */
    @Autowired(required = false)
    public void setQuotaHolds(QuotaHolds quotaHolds) {
        this.quotaHolds = quotaHolds;
    }

    private CustomerBudgetStorePort customerBudgetStore = CustomerBudgetStorePort.EMPTY;
    private CustomerSpendPort customerSpend = CustomerSpendPort.UNLIMITED;
    private CustomerBudgetGate customerBudgets = CustomerBudgetGate.NONE;

    @Autowired(required = false)
    public void setCustomerBudgetStore(CustomerBudgetStorePort store) {
        this.customerBudgetStore = store;
        this.customerBudgets = new CustomerBudgetGate(customerBudgetStore, customerSpend);
    }

    @Autowired(required = false)
    public void setCustomerSpend(CustomerSpendPort spend) {
        this.customerSpend = spend;
        this.customerBudgets = new CustomerBudgetGate(customerBudgetStore, customerSpend);
    }

    @Autowired(required = false)
    public void setIpAllowlist(IpAllowlistStorePort ipAllowlist) {
        this.ipAllowlist = ipAllowlist;
    }

    public Admission admit(String authorization, String clientIp, long estimatedTokens) {
        return admit(open(), authorization, clientIp, estimatedTokens, QuotaHolds.CustomerCharge.NONE);
    }

    /**
     * Issue #109: as {@link #admit(String, String, long)}, holding an admitted
     * request against its end customer's monthly budget on the key too, refusing
     * with 429 customer_budget_exceeded (and releasing the key's quota) when over.
     */
    public Admission admit(String authorization, String clientIp, long estimatedTokens,
                           RequestAttribution attribution, BigDecimal estimateUsd) {
        return admit(open(), authorization, clientIp, estimatedTokens, attribution, estimateUsd);
    }

    /** As the method above, into a {@code hold} that the caller settles or releases when the request ends, whatever is thrown here. */
    Admission admit(QuotaHolds.Hold hold, String authorization, String clientIp, long estimatedTokens,
                    RequestAttribution attribution, BigDecimal estimateUsd) {
        return admit(hold, authorization, clientIp, estimatedTokens, new QuotaHolds.CustomerCharge(customerBudgets, attribution, estimateUsd));
    }

    private Admission admit(QuotaHolds.Hold hold, String authorization, String clientIp, long estimatedTokens, QuotaHolds.CustomerCharge customer) {
        if (authorization == null || authorization.isBlank()) {
            return anonymous(clientIp);
        }
        String rawKey = authorization.startsWith("Bearer ") ? authorization.substring(7) : authorization;
        return apiKeyLookupPort.findByRawKey(rawKey)
                .map(key -> admitKey(hold, key, clientIp, estimatedTokens, customer))
                .orElseGet(() -> anonymous(clientIp));
    }

    /** Issue #109: counts a finished request's cost against its end customer's budget, when one applies. */
    public void charge(Admission admission, RequestAttribution attribution, BigDecimal costUsd) {
        if (admission instanceof Admission.Admitted admitted) {
            customerBudgets.charge(admitted.key().keyId(), attribution, costUsd);
        }
    }

    /**
     * Replaces the reservation with actual usage and frees the concurrency slot
     * and the customer's budget. Only the first call for an admission does
     * anything; none does for unmetered or refused requests.
     */
    public void settle(Admission admission, long actualTokens) {
        if (admission instanceof Admission.Admitted admitted) {
            admitted.hold().settle(actualTokens);
        }
    }

    private Admission admitKey(QuotaHolds.Hold hold, ApiKeyContext key, String clientIp, long estimatedTokens, QuotaHolds.CustomerCharge customer) {
        if (!ipAllowlist.find(key.keyId()).permits(clientIp)) {
            return refuseKey(403, "ip_not_allowed", "This API key may not be used from address " + clientIp);
        }
        if (spendAnomalyMonitor != null && spendAnomalyMonitor.isPaused(key.keyId())) {
            return refuseKey(429, "key_paused_anomaly", "This API key is paused after a spend anomaly; an operator must unpause it.");
        }
        return reserve(hold, key, estimatedTokens, customer);
    }

    private Admission refuseKey(int status, String code, String detail) {
        if (metrics != null) {
            metrics.recordKeyRefusal(code);
        }
        return new Admission.Refused(status, code, detail, null);
    }

    private Admission reserve(QuotaHolds.Hold hold, ApiKeyContext key, long estimatedTokens, QuotaHolds.CustomerCharge customer) {
        QuotaHolds.Outcome outcome;
        try {
            outcome = hold.reserve(key, UUID.randomUUID().toString(), estimatedTokens, customer);
        } catch (CancellationException clientGone) {
            return new Admission.GivenUp(key);
        }
        return switch (outcome) {
            case QuotaHolds.Outcome.Admitted admitted -> new Admission.Admitted(key, admitted.allowed(), hold);
            case QuotaHolds.Outcome.OverCustomerBudget over ->
                    new Admission.Refused(429, CustomerBudgetGate.ERROR_CODE, customerBudgets.exceededMessage(customer.attribution()), null);
            case QuotaHolds.Outcome.Rejected refused -> new Admission.Refused(429, refused.rejected().reason(),
                    "Quota exceeded: " + refused.rejected().reason(), refused.rejected().remainingMonthlyTokens());
        };
    }

    private Admission anonymous(String clientIp) {
        if (!allowAnonymous) {
            return new Admission.Refused(401, "unauthenticated",
                    "A valid API key is required. Send it as 'Authorization: Bearer <key>'.", null);
        }
        return ipRateLimitPort.tryConsume(clientIp)
                ? new Admission.Unmetered()
                : new Admission.Refused(429, "ip_rate_limited", "Too many unauthenticated requests from this address", null);
    }
}
