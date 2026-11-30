package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.BudgetAlertDedupePort;
import com.aether.gateway.quota.BudgetAlertDedupeContract;

class InMemoryBudgetAlertDedupeTest extends BudgetAlertDedupeContract {

    @Override
    protected BudgetAlertDedupePort dedupe() {
        return new InMemoryBudgetAlertDedupe();
    }
}
