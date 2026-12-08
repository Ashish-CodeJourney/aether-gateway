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
