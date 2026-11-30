package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.BudgetAlert;

public interface BudgetAlertNotifierPort {

    BudgetAlertNotifierPort NONE = alert -> true;

    boolean deliver(BudgetAlert alert);
}
