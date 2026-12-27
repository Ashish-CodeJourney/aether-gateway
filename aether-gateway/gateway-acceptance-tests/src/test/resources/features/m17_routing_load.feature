Feature: Routing configuration is checked when it is loaded

  @m17 @issue-196
  Scenario Outline: A provider without a setting its type requires is rejected by name, type and setting
    Given an operator adds a "<type>" provider named "incomplete" with settings "<settings>"
    When the operator reloads the routing policy
    Then the reload is rejected as a bad request
    And the rejection says "Provider 'incomplete' of type '<type>' requires <requirement>"
    And a chat completion through the "mock" route is still served

    Examples:
      | type              | settings          | requirement              |
      | mock              |                   | 'baseUrl'                |
      | ollama            |                   | 'baseUrl'                |
      | openai-compatible |                   | 'baseUrl'                |
      | bedrock           |                   | 'region'                 |
      | vertex            | region=us-east5   | 'project'                |
      | azure-openai      |                   | 'resource' or 'endpoint' |

  @m17 @issue-196
  Scenario: A provider with no type is a mock provider and needs the mock server's address
    Given an operator adds a provider named "untyped" with no type and no base URL
    When the operator reloads the routing policy
    Then the reload is rejected as a bad request
    And the rejection says "Provider 'untyped' of type 'mock' (the default when 'type' is not set) requires 'baseUrl'"
    And a chat completion through the "mock" route is still served

  @m17 @issue-196
  Scenario: A chain member without a model is rejected instead of failing each request
    Given an operator adds a route "incomplete" whose chain member names no model
    When the operator reloads the routing policy
    Then the reload is rejected as a bad request
    And the rejection says "Route 'incomplete' chain member 1 (provider 'echo') requires 'model'"
    And a chat completion through the "mock" route is still served
