package com.aether.gateway.admin.web;

/** Issue #30: {@code POST /admin/prompts/{name}/versions/{v}/evaluate}; minScore defaults to 1.0 (every case must pass). */
record EvaluateRequestDto(String model, Double minScore) {
}
