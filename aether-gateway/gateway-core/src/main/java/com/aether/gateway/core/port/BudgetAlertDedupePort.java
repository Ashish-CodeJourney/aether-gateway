package com.aether.gateway.core.port;

import java.time.YearMonth;

public interface BudgetAlertDedupePort {

    boolean markFired(String keyId, YearMonth month, String alertId);

    void release(String keyId, YearMonth month, String alertId);
}
