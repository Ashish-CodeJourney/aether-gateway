Feature: MCP gateway

  @m13 @mcp
  Scenario: An MCP server URL pointing at a private address is rejected
    When an operator registers an MCP server "internal" at "http://127.0.0.1:9/mcp"
    Then the MCP server registration is rejected with status 400

  @m13 @mcp
  Scenario: The MCP endpoint requires an Aether API key
    When an MCP client posts an "initialize" request to "/mcp/github" without an API key
    Then the MCP response has status 401 and a JSON-RPC error

  @m13 @mcp
  Scenario: An API key cannot reach an MCP server it has no grant for
    Given an API key with no MCP grants
    When that key posts an "initialize" request to "/mcp/github"
    Then the MCP response has status 404 and a JSON-RPC error

  @m13 @mcp
  Scenario: An MCP client through the gateway sees only its allowed tools and a disallowed call is refused and audited
    Given a stub MCP server registered as "stubtools" offering tools "read_file,delete_file"
    And an API key granted only tool "read_file" on "stubtools"
    When that key lists the tools on "stubtools"
    Then the listed tools are exactly "read_file"
    When that key calls tool "read_file" on "stubtools"
    Then the tool call succeeds
    When that key calls tool "delete_file" on "stubtools"
    Then the tool call is refused with JSON-RPC error -32602
    And the stub MCP server never received a call to "delete_file"
    And the MCP tool-call audit records "delete_file" on "stubtools" as "denied"

  @m13 @mcp
  Scenario: Tool calls beyond a key's per-minute limit are refused
    Given a stub MCP server registered as "limited" offering tools "read_file"
    And an API key granted all tools on "limited" with 1 tool call per minute
    When that key calls tool "read_file" on "limited"
    Then the tool call succeeds
    When that key calls tool "read_file" on "limited"
    Then the MCP response has status 429 and a JSON-RPC error
    And the MCP tool-call audit records "read_file" on "limited" as "rate_limited"
