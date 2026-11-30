package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.BudgetAlertDedupePort;

import java.time.YearMonth;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryBudgetAlertDedupe implements BudgetAlertDedupePort {

    private final Set<String> fired = ConcurrentHashMap.newKeySet();

    @Override
    public boolean markFired(String keyId, YearMonth month, String alertId) {
        return fired.add(marker(keyId, month, alertId));
    }

    @Override
    public void release(String keyId, YearMonth month, String alertId) {
        fired.remove(marker(keyId, month, alertId));
    }

    private static String marker(String keyId, YearMonth month, String alertId) {
        return month + "|" + keyId + "|" + alertId;
    }
}
