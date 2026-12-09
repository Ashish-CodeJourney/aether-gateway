Feature: Cost-aware tiered routing: easy prompts go to a cheaper model

  @issue-28
  Scenario: An easy prompt on a tiered route is served by the cheap tier
    When a client sends the easy prompt "What is 2 + 2?" to the "tiered" route
    Then the response is served by the "cheap" tier through "mock-primary"

  @issue-28
  Scenario: A hard prompt on a tiered route is served by the strong tier
    When a client sends a prompt of 5000 characters to the "tiered" route
    Then the response is served by the "strong" tier through "mock-fallback"

  @issue-28
  Scenario: A client forces the strong tier
    When a client sends the easy prompt "What is 2 + 2?" to the "tiered" route forcing the "strong" tier
    Then the response is served by the "strong" tier through "mock-fallback"

  @issue-28
  Scenario: Shadow mode records the classifier's choice without acting on it
    When a client sends the easy prompt "What is 2 + 2?" to the "tiered-shadow" route
    Then the response is served by the "strong" tier through "mock-fallback"
    And the classifier's choice is reported as "cheap"
    And the request log records route "tiered-shadow" served by the "strong" tier with "cheap" classified

  @issue-28
  Scenario: Failover still works within the cheap tier
    Given the mock provider is configured to fail every request with a 503
    When a client sends the easy prompt "What is 2 + 2?" to the "tiered" route
    Then the response is served by the "cheap" tier through "mock-fallback"

  @issue-28
  Scenario: Savings against always using the strong tier are reported per request and in the admin costs
    When a client sends the easy prompt "Name a primary colour." to the "tiered" route
    Then the response is served by the "cheap" tier
    And the response reports its estimated tier savings
    And the admin costs report the "tiered" route with at least 1 cheap-tier request

  @issue-28
  Scenario: A streamed response on a tiered route ends with its estimated tier savings
    When a client streams the easy prompt "Name a primary colour." to the "tiered" route
    Then the stream's cost summary reports its estimated tier savings
