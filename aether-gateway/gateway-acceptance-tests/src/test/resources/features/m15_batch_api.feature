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

  @m15 @batch
  # The acceptance gateway assumes 12 output tokens per request, so 2 short requests estimate 28 tokens.
  Scenario: A batch whose estimate does not fit the key's remaining budget is refused before it reaches the provider
    Given both mock providers are healthy
    And an API key for batch work with a budget of 20 tokens
    When that key uploads a batch input file of 2 chat requests for model "mock"
    And that key tries to create a batch from the uploaded file
    Then the batch request is refused with status 429

  @m15 @batch
  Scenario: An Anthropic Message Batch runs through the same pipeline and reports Anthropic-format results
    Given both mock providers are healthy
    And an API key for batch work
    When that key creates an Anthropic message batch of 2 requests for model "mock"
    And that key retrieves the message batch
    Then the message batch has ended with 2 succeeded requests
    When that key reads the message batch results
    Then the message batch results have 2 succeeded lines
    And the key's budget shows 44 tokens used at batch prices
