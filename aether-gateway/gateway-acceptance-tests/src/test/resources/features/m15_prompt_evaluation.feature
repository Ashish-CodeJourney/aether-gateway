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
    Then the evaluation fails, naming the missing word
    And promoting version 2 to "production" is refused by the evaluation gate
