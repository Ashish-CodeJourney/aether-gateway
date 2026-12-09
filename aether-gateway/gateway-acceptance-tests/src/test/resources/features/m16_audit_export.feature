Feature: Audit export

  Regulated teams keep a long-term record of LLM usage outside the
  gateway's own database. With audit export on, every request is sent as
  a structured record to the configured sink; prompt and response text is
  left out unless body capture is turned on for the key.

  @audit-export
  Scenario: A chat completion is exported as an audit record without its prompt
    Given an API key without audit body capture
    When the key sends a chat completion with the prompt "quarterly merger plan for Acme"
    Then an audit record for the request reaches the OTLP endpoint with its route, provider and model
    And no exported audit record contains "quarterly merger plan"
