Feature: Prompt version rollback with no restart

  @m7 @F7.4
  Scenario: Rolling back the production alias takes effect immediately
    Given prompt "support-reply" has version 1 and version 2
    And alias "production" points at version 2
    When a client sends a request referencing "support-reply@production"
    Then the response reflects version 2's template
    When the "production" alias is repointed to version 1 via the admin API
    And a client sends a request referencing "support-reply@production"
    Then the response reflects version 1's template

  @m7 @F8.5
  Scenario: Gateway API keys cannot access admin endpoints
    Given a valid gateway API key with no admin privileges
    When that key is used to call an admin endpoint
    Then the response status is 401 or 403

  @m7 @F8.5
  Scenario: The correct admin key can access admin endpoints
    When the correct admin key is used to call an admin endpoint
    Then the admin call succeeds

  @m7 @F6.3
  Scenario: The cost model can be reloaded without a restart
    When the correct admin key is used to reload the cost model
    Then the admin call succeeds

  @m7 @F8.5
  Scenario: Gateway API keys cannot reload the cost model
    Given a valid gateway API key with no admin privileges
    When that key is used to reload the cost model
    Then the response status is 401 or 403

  @m7 @lite-only @issue-112
  Scenario: A registered prompt is cached on its version and variable values
    Given a prompt with two versions that both fill an "order" slot
    When a client asks prompt version 1 on the "echo" route with order "42"
    Then the templated reply was served with cache outcome "MISS"
    When a client asks prompt version 1 on the "echo" route with order " 42 "
    Then the templated reply was served with cache outcome "EXACT_HIT"
    When a client asks prompt version 1 on the "echo" route with order "43"
    Then the templated reply was served with cache outcome "MISS"
    When a client asks prompt version 2 on the "echo" route with order "42"
    Then the templated reply was served with cache outcome "MISS"
