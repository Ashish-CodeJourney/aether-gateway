package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.CreatedApiKey;

import java.util.List;
import java.util.Optional;

/** Creates, lists, updates and deletes API keys. {@link ApiKeyLookupPort} is the lookup used to authenticate a request. */
public interface ApiKeyAdminPort {

    CreatedApiKey create(String name, List<String> tags, Integer rpsLimit, Integer concurrencyLimit, Long monthlyTokenBudget,
                       Integer maxReasoningBudgetTokens);

    List<ApiKeySummary> list();

    Optional<ApiKeySummary> update(String id, Boolean enabled, Integer rpsLimit, Integer concurrencyLimit, Long monthlyTokenBudget,
                                   Integer maxReasoningBudgetTokens);

    boolean delete(String id);
}
