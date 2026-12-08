Feature: Images and documents travel with the conversation instead of being dropped

  @m14 @multimodal
  Scenario: An image in OpenAI format reaches the provider and bypasses the cache
    Given the mock provider has no configured delay
    When a client sends an OpenAI chat completion with 1 inline image
    Then the multimodal response status is 200
    And the assistant reply reports 1 attachment
    And the multimodal response bypassed the cache

  @m14 @multimodal
  Scenario: An image block in Anthropic format reaches the provider
    Given the mock provider has no configured delay
    When a client sends an Anthropic Messages request with 1 inline image
    Then the multimodal response status is 200
    And the Messages reply reports 1 attachment

  @m14 @multimodal
  Scenario: An image in Responses format reaches the provider
    Given the mock provider has no configured delay
    When a client sends a Responses request with 1 inline image
    Then the multimodal response status is 200
    And the Responses output reports 1 attachment

  @m14 @multimodal
  Scenario: Attachments over the per-request limit (1 MiB in this suite) get a 413 before any provider call
    Given the mock provider has no configured delay
    When a client sends an OpenAI chat completion with a 2 MiB inline image
    Then the multimodal response status is 413
    And the multimodal error is "attachments_too_large"
