package com.aether.gateway.admin.web;

import java.util.List;

public record PiiPolicyDto(String mode, List<String> categories) {
}
