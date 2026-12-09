package com.aether.gateway.core.domain.optimise;

/**
 * Issue #113: strips descriptions and examples from one OpenAI-format tool
 * definition's parameter schema. gateway-core holds tools as opaque JSON, so
 * the JSON-aware implementation lives in an adapter.
 */
@FunctionalInterface
public interface ToolSchemaCompactor {

    ToolSchemaCompactor NONE = toolJson -> toolJson;

    String compact(String toolJson);
}
