package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.PayloadLimits;

/** The payload limits that apply to a key; {@code keyId} is null for anonymous traffic. */
@FunctionalInterface
public interface PayloadLimitsPort {

    PayloadLimitsPort NONE = keyId -> PayloadLimits.NONE;

    PayloadLimits limitsFor(String keyId);
}
