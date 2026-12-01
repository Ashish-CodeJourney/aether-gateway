package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.pii.PiiPolicy;

import java.util.Optional;

public interface PiiPolicyAdminPort {

    Optional<PiiPolicy> find(String keyId);

    boolean update(String keyId, PiiPolicy policy);
}
