Feature: Evaluation runs tied to the prompt registry

  Background:
    Given prompt "translate-eval" has a working version 1 and a broken version 2
    And an evaluation suite for "translate-eval" whose cases expect the input word in the reply, with the promotion gate on

  @m15 @issue-30
  Scenario: A working version passes its evaluation and can be promoted
    When version 1 of "translate-eval" is evaluated through the "echo" route
    Then the evaluation passes
    And every case reports its latency and token counts
    And the stored run can be fetched by its id
    And promoting version 1 to "production" succeeds

  @m15 @issue-30
  Scenario: A deliberately broken version fails its evaluation and promotion is blocked
    When version 2 of "translate-eval" is evaluated through the "echo" route
    Then the evaluation fails with a reason per case
    And promoting version 2 to "production" is refused by the evaluation gate

  @m15 @issue-30
  Scenario: Judge and JSON-schema cases are graded through the gateway by any route
    Given an evaluation suite for "translate-eval" with a judge case and a JSON-schema case
    When version 1 of "translate-eval" is evaluated through the "echo" route without a judge model
    Then the run is rejected because no judge model is configured
    When version 1 of "translate-eval" is evaluated through the "echo" route with the "echo" route as judge
    Then the judge case shows the judge route was asked with the rubric and the output
    And the JSON-schema case fails because the reply is not JSON
