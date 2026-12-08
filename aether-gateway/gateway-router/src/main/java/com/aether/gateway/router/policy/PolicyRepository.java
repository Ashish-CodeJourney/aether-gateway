package com.aether.gateway.router.policy;

import com.aether.gateway.core.domain.policy.PolicySet;
import com.aether.gateway.core.port.PolicyPort;
import com.aether.gateway.core.port.PolicyReloadUseCase;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Issue #32: holds the rules from policies.yaml, hot-reloaded like
 * routing.yaml. A reload that fails to read or parse leaves the previous
 * rules in force. A missing file means no rules.
 */
public class PolicyRepository implements PolicyPort, PolicyReloadUseCase {

    private final Path configPath;
    private final PolicyYamlParser parser = new PolicyYamlParser();
    private final AtomicReference<PolicySet> policies = new AtomicReference<>(PolicySet.EMPTY);

    public PolicyRepository(Path configPath) {
        this.configPath = configPath;
        reload();
    }

    @Override
    public synchronized void reload() {
        if (!Files.exists(configPath)) {
            policies.set(PolicySet.EMPTY);
            return;
        }
        try {
            policies.set(parser.parse(Files.readString(configPath)));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read policies from " + configPath, e);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid policies in " + configPath + ": " + e.getMessage(), e);
        }
    }

    @Override
    public PolicySet current() {
        return policies.get();
    }
}
