package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.IpAllowlist;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.proxy.web.RequestAdmission.Admission;
import com.aether.gateway.quota.inmemory.InMemoryIpAllowlistStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequestAdmissionIpAllowlistTest {

    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000116";

    private final ApiKeyLookupPort keys = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final com.aether.gateway.core.port.MetricsPort metrics = mock(com.aether.gateway.core.port.MetricsPort.class);

    private RequestAdmission admission(String... allowlist) {
        when(keys.findByRawKey("sk-test")).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, null, null)));
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        var store = new InMemoryIpAllowlistStore();
        store.save(KEY_ID, IpAllowlist.of(List.of(allowlist)));
        var admission = new RequestAdmission(keys, quotaPort, mock(IpRateLimitPort.class), false);
        admission.setMetrics(metrics);
        admission.setIpAllowlist(store);
        return admission;
    }

    @Test
    void aKeyUsedFromOutsideItsAllowlistIsRefusedWith403BeforeAnyQuotaIsReserved() {
        Admission result = admission("10.0.0.0/8").admit("Bearer sk-test", "198.51.100.7", 10);

        assertThat(result).isInstanceOfSatisfying(Admission.Refused.class, refused -> {
            assertThat(refused.status()).isEqualTo(403);
            assertThat(refused.code()).isEqualTo("ip_not_allowed");
        });
        verify(quotaPort, never()).checkAndReserve(any(), anyString(), anyLong());
        verify(metrics).recordKeyRefusal("ip_not_allowed");
    }

    @Test
    void aKeyUsedFromInsideItsAllowlistIsAdmitted() {
        assertThat(admission("10.0.0.0/8").admit("Bearer sk-test", "10.9.9.9", 10)).isInstanceOf(Admission.Admitted.class);
    }

    @Test
    void aKeyPausedForASpendAnomalyIsRefusedWith429BeforeAnyQuotaIsReserved() {
        var anomalies = new com.aether.gateway.quota.inmemory.InMemorySpendAnomalyStore();
        anomalies.configure(KEY_ID, new com.aether.gateway.core.domain.anomaly.SpendAnomalySettings(
                com.aether.gateway.core.domain.anomaly.AnomalyAction.BLOCK, new java.math.BigDecimal("3"), java.math.BigDecimal.ONE));
        anomalies.recordAlert(KEY_ID, java.time.Instant.now(), true);
        RequestAdmission admission = admission();
        admission.setSpendAnomalyMonitor(new com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor(
                anomalies, com.aether.gateway.core.port.SpendAnomalyNotifierPort.NONE, java.time.Clock.systemUTC(),
                java.time.Duration.ofMinutes(5), java.time.Duration.ofHours(24)));

        Admission result = admission.admit("Bearer sk-test", "198.51.100.7", 10);

        assertThat(result).isInstanceOfSatisfying(Admission.Refused.class, refused -> {
            assertThat(refused.status()).isEqualTo(429);
            assertThat(refused.code()).isEqualTo("key_paused_anomaly");
        });
        verify(quotaPort, never()).checkAndReserve(any(), anyString(), anyLong());
        verify(metrics).recordKeyRefusal("key_paused_anomaly");
    }
}
