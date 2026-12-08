Feature: Batch API

  @m15 @batch
  Scenario: A JSONL batch completes against the provider and its results download in OpenAI's output format
    Given both mock providers are healthy
    And an API key for batch work
    When that key uploads a batch input file of 2 chat requests for model "mock"
    And that key creates a batch from the uploaded file
    And that key retrieves the batch
    Then the batch status is "completed" with 2 completed requests
    When that key downloads the batch results
    Then the results have 2 lines in OpenAI's batch output format
    And the key's budget shows 44 tokens used at batch prices

  @m15 @batch
  Scenario: Another API key cannot see a batch
    Given both mock providers are healthy
    And an API key for batch work
    When that key uploads a batch input file of 2 chat requests for model "mock"
    And that key creates a batch from the uploaded file
    And a different API key retrieves the batch
    Then the batch request is refused with status 404

  @m15 @batch
  Scenario: The batch API needs an API key
    When a client retrieves batch "batch_anything" without an API key
    Then the batch request is refused with status 401
