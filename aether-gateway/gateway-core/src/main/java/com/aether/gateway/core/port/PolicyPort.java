package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.policy.PolicySet;

/** The policy rules currently in force. */
@FunctionalInterface
public interface PolicyPort {

    PolicyPort NONE = () -> PolicySet.EMPTY;

    PolicySet current();
}
