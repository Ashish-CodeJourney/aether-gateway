Feature: Upstream timeouts: a provider that stops answering does not hang the request

  The routes used here allow a provider one second. The primary mock
  provider is told to sit on every request for a minute, which is what a
  provider that accepts a connection and then says nothing looks like.

  @m17 @issue-193
  Scenario: A chat request fails over when the primary provider does not answer in time
    Given the primary provider accepts requests and does not answer for 60 seconds
    When a client sends a chat completion request to the route "impatient-chat"
    Then the impatient request succeeded within 8 seconds
    And the impatient request was served by "mock-fallback" after trying "mock-primary"

  @m17 @issue-193
  Scenario: A streaming request fails over when the primary provider does not start its stream in time
    Given the primary provider accepts requests and does not answer for 60 seconds
    When a client sends a streaming chat completion request to the route "impatient-stream"
    Then the impatient request succeeded within 8 seconds
    And the impatient request was served by "mock-fallback" after trying "mock-primary"
    And the impatient stream is delivered in full

  @m17 @issue-193 @embeddings
  Scenario: An embeddings request fails over when the primary provider does not answer in time
    Given the primary provider accepts requests and does not answer for 60 seconds
    When a client requests embeddings from the route "impatient-embeddings"
    Then the impatient request succeeded within 8 seconds
    And the impatient embeddings request was served by "mock-fallback" after more than 1 attempt

  @m17 @issue-193
  Scenario: With no other provider to try, the client gets a 504 provider_timeout instead of waiting
    Given the primary provider accepts requests and does not answer for 60 seconds
    When a client sends a chat completion request to the route "impatient-alone"
    Then the impatient request failed within 8 seconds with status 504 and error code "provider_timeout"
