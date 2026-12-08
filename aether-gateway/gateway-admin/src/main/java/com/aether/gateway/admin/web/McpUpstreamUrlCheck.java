package com.aether.gateway.admin.web;

@FunctionalInterface
public interface McpUpstreamUrlCheck {

    void check(String serverName, String url);
}
