Feature: SSRF protection on provider base URLs

  @m9 @F9.3
  Scenario: A provider base URL pointing at a private IP is rejected
    Given an operator attempts to configure a provider base URL pointing at a private IP range
    When the routing policy is reloaded with that configuration
    Then the configuration is rejected
    And a subsequent chat completion request through the "mock" route still succeeds

  @m9 @F9.3 @issue-166
  Scenario: A self-hosted provider on a host the operator allow-listed loads and serves requests
    Given an operator configures a self-hosted "openai-compatible" provider at host "localhost"
    When the routing policy is reloaded with that configuration
    Then the configuration is accepted
    And a chat completion request through the "self-hosted" route is served by the "self-hosted" provider

  @m9 @F9.3 @issue-166
  Scenario: The same self-hosted provider is rejected when its host is not on the allow-list
    Given an operator configures a self-hosted "openai-compatible" provider at host "127.0.0.1"
    When the routing policy is reloaded with that configuration
    Then the configuration is rejected
    And the rejection names the setting that would allow the host
    And a subsequent chat completion request through the "mock" route still succeeds
