Feature: A/B traffic split between two routes, sticky per session

  @issue-29
  Scenario: Callers are split between both arms of an A/B route
    When 20 clients with different sessions each send a request to the "ab-split" route
    Then some clients are served by the "control" arm through "mock-fallback"
    And some clients are served by the "candidate" arm through "mock-primary"

  @issue-29
  Scenario: A session stays on the same arm
    When 10 clients with different sessions each send 3 requests to the "ab-split" route
    Then every client is served by the same arm on each of its requests

  @issue-29
  Scenario: The request log records the arm that served a request
    When a client with session "ab-log-check" sends a request to the "ab-split" route
    Then the request log records route "ab-split" served by the arm reported to the client
