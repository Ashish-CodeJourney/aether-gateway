package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.pii.PiiPolicy;

@FunctionalInterface
public interface PiiPolicyLookupPort {

    PiiPolicy policyFor(String keyId);
}
