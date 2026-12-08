package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.injection.InjectionMode;

/** Issue #31: the tool-result screening mode that applies to one API key. */
@FunctionalInterface
public interface ToolResultPolicyLookupPort {

    ToolResultPolicyLookupPort OFF = keyId -> InjectionMode.OFF;

    InjectionMode modeFor(String keyId);
}
