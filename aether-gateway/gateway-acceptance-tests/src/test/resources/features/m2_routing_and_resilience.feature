Feature: Routing and resilience: failover to a healthy provider

  @m2 @F3.2 @AC6
  Scenario: Primary provider fails, request succeeds via fallback
    Given the mock provider is configured to fail every request with a 503
    When a client sends a chat completion request through the gateway
    Then the response is successful
    And the response was returned within 500 milliseconds

  @m2 @F2.7
  Scenario: Routing policy hot reload takes effect without a restart
    Given the mock provider is configured to fail every request with a 503
    When the routing policy is reloaded
    And a client sends a chat completion request through the gateway
    Then the response is successful

  @m2 @F3.2 @issue-1
  Scenario: A streaming request fails over to the fallback before its first chunk
    Given the mock provider is configured to fail every request with a 503
    When a client sends a streaming chat completion request through the gateway
    Then the stream is delivered in full
    And the stream was served by "mock-fallback" after 3 attempts

  @m2 @F3.2 @issue-187
  Scenario: A 500 from the primary provider fails over like a 503
    Given the primary provider is taking chat traffic
    And the mock provider is configured to fail every request with a 500
    When a client sends an uncached chat completion request through the gateway
    Then the response is successful
    And the response was served by "mock-fallback" after trying "mock-primary"

  @m2 @F3.2 @issue-187
  Scenario: A streaming request fails over on a 500 before its first chunk
    Given the primary provider is taking chat traffic
    And the mock provider is configured to fail every request with a 500
    When a client sends a streaming chat completion request through the gateway
    Then the stream is delivered in full
    And the response was served by "mock-fallback" after trying "mock-primary"
