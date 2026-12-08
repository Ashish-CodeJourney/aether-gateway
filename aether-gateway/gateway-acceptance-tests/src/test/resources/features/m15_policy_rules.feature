Feature: Organisation policy rules as configuration

  Operators write rules in policies.yaml and reload them without a
  restart. A request a rule denies is refused with 403 before any quota
  is reserved or provider called, and the response names the rule.

  @m15 @policies
  Scenario: A tagged key is held to its allowed routes
    Given the policy file allows keys tagged "team:research" only the "mock-secondary" route
    And the policies are reloaded
    And an API key tagged "team:research"
    When that key requests the "mock" route
    Then the policy response status is 403
    And the policy response names rule "research-routes"

  @m15 @policies
  Scenario: A key without the tag is not affected
    Given the policy file allows keys tagged "team:research" only the "mock-secondary" route
    And the policies are reloaded
    And an API key tagged "team:sales"
    When that key requests the "mock" route
    Then the policy response status is 200

  @m15 @policies
  Scenario: An invalid policy file is rejected and the previous rules stay in force
    Given the policy file allows keys tagged "team:research" only the "mock-secondary" route
    And the policies are reloaded
    When the policy file is replaced with an invalid one and reloaded
    Then the reload is rejected with status 400
    And an API key tagged "team:research"
    When that key requests the "mock" route
    Then the policy response status is 403
