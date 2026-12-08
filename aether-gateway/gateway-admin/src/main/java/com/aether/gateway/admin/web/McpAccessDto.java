package com.aether.gateway.admin.web;

import java.util.List;
import java.util.Map;

public record McpAccessDto(Map<String, List<String>> servers) {
}
