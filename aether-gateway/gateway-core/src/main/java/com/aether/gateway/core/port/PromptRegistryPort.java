package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.PromptVersion;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Named prompt templates with immutable versions and mutable
 * aliases (e.g. {@code production}/{@code staging}). Rollback is
 * modelled as re-pointing an alias to a prior version - there is no
 * separate "rollback" operation, {@link #setAlias} is both the promote
 * and the rollback path, and it needs no gateway restart.
 */
public interface PromptRegistryPort {

    Optional<PromptVersion> findByNameAndVersion(String promptName, int version);

    Optional<PromptVersion> findByNameAndAlias(String promptName, String alias);

    String createPrompt(String promptName);

    PromptVersion createVersion(String promptName, List<ChatMessage> template, Set<String> variables, String modelDefaultsJson);

    void setAlias(String promptName, String alias, int version);
}
