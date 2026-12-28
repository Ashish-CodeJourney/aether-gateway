Feature: Retry-After: a provider that says how long to wait is left alone that long

  The gateway waits up to 10 seconds before it asks the same provider
  again, never waits before asking another one, and tells the client how
  long to wait when nobody could serve the request.

  @m19 @issue-188
  Scenario: A provider that asks for a longer wait than the gateway allows is failed over at once
    Given the primary provider is rate limited and asks to be left alone for 40 seconds
    When a client sends a chat completion request to the busy route "busy-chat"
    Then the busy request was served by "mock-fallback" within 8 seconds
    And the client is not told to wait

  @m19 @issue-188
  Scenario: Other requests leave a rate limited provider alone until its wait is over
    Given the primary provider is rate limited and asks to be left alone for 40 seconds
    And a client sends a streaming chat completion request to the busy route "busy-later"
    And the primary provider would answer again
    When a client sends a streaming chat completion request to the busy route "busy-later"
    Then the busy request was served by "mock-fallback" within 8 seconds

  @m19 @issue-188
  Scenario Outline: When nobody can serve the request, the client is told the shortest wait
    Given the primary provider is rate limited and asks to be left alone for 40 seconds
    And the fallback provider is rate limited and asks to be left alone for 20 seconds
    When a client sends <request> to the busy route "<route>"
    Then the busy request failed with status 502 and error code "no_healthy_provider"
    And the client is told to wait between 10 and 20 seconds

    Examples:
      | request                             | route                  |
      | a chat completion request           | busy-both-chat         |
      | a streaming chat completion request | busy-both-stream       |
      | an embeddings request               | busy-both-embeddings   |

  @m19 @issue-188
  Scenario: A short wait is waited for before the same provider is asked again
    Given the primary provider is rate limited and asks to be left alone for 2 seconds
    When a client sends a chat completion request to the busy route "busy-alone"
    Then the busy request failed with status 502 and error code "no_healthy_provider"
    And the gateway asked the provider 2 times and waited at least 2 seconds
