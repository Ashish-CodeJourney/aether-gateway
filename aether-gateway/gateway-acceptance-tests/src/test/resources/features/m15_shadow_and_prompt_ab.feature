Feature: Shadow traffic and A/B between prompt versions

  @issue-29
  Scenario: About ten percent of a shadowed route's requests produce a shadow record
    When a client sends 100 requests to the "shadow-tenth" route
    Then every response came from the route's own provider "mock-fallback"
    And between 1 and 30 shadow records exist for the "shadow-tenth" route against "ab-candidate"

  @issue-29
  Scenario: A judged shadow is compared with its route in the experiments view
    When a client sends 3 requests to the "shadow-judged" route
    Then 3 shadow records exist for the "shadow-judged" route against "ab-candidate"
    And the experiments view lists the "shadow-judged" route against "ab-candidate" with 3 mirrored calls

  @issue-29
  Scenario: A shadow with no budget never calls its candidate
    When a client sends 5 requests to the "shadow-no-budget" route
    Then every response came from the route's own provider "mock-fallback"
    And no shadow records exist for the "shadow-no-budget" route

  @issue-29
  Scenario: Callers are split between two prompt versions and stay on theirs
    Given a prompt "ab-greeting" with two versions
    When 12 clients with different sessions each send 2 requests for prompt "ab-greeting" to the "prompt-ab" route
    Then clients on the "control" arm get prompt version 1 and clients on the "candidate" arm get version 2
    And every prompt client is served by the same arm on each of its requests

  @issue-29
  Scenario: The experiments view compares the arms of an A/B route
    When 10 clients with different sessions each send a request to the "ab-split" route
    Then the experiments view lists requests, error rate, latency and cost for the arms of "ab-split"
