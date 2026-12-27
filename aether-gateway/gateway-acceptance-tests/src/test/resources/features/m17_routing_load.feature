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

  @m17 @issue-198
  Scenario: A provider whose key variable is not set is passed over to the next provider and shown as having no credentials
    Given an operator adds an "openai" provider named "keyless" whose key variable "AETHER_ACCEPTANCE_KEY_NEVER_SET" is not set
    And an operator adds a route "keyless-first" that tries "keyless" before "mock-fallback"
    When the operator reloads the routing policy
    Then the reload is accepted
    And a chat completion through the "keyless-first" route is served by "mock-fallback" after passing over "keyless"
    And provider health shows "keyless" with missing credentials, naming "AETHER_ACCEPTANCE_KEY_NEVER_SET"
    And provider health shows "mock-fallback" with credentials

  @m17 @issue-198
  Scenario: When the only provider of a route has no credentials the caller is told so without a call upstream
    Given an operator adds an "openai" provider named "keyless" whose key variable "AETHER_ACCEPTANCE_KEY_NEVER_SET" is not set
    And an operator adds a route "keyless-only" that tries only "keyless"
    When the operator reloads the routing policy
    Then the reload is accepted
    And a chat completion through the "keyless-only" route is refused with status 401 and code "provider_credentials_missing"
    And the refusal does not name "AETHER_ACCEPTANCE_KEY_NEVER_SET"
