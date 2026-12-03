Feature: OpenAI Responses API clients talk to the gateway through /v1/responses

  @m12 @responses-api
  Scenario: A non-streaming Responses request gets a completed response object
    Given the mock provider has no configured delay
    And a Responses API client holds a valid gateway API key
    When the Responses API client sends input "Say hello" to model "mock"
    Then the Responses API status is 200
    And the response is completed with output text starting with "Mock response for model mock"
    And the response reports input and output token usage
    And the Responses API reply carries the gateway's cost header

  @m12 @responses-api
  Scenario: A streaming Responses request ends with response.completed
    Given the mock provider has no configured delay
    And a Responses API client holds a valid gateway API key
    When the Responses API client streams input "Say hello" to model "mock"
    Then the Responses API stream opens with "response.created" and ends with "response.completed"
    And the streamed output text starts with "Mock streaming response for model mock"

  @m12 @responses-api
  Scenario: A stateful Responses request is refused
    Given a Responses API client holds a valid gateway API key
    When the Responses API client sends a request with a previous_response_id
    Then the Responses API status is 400
    And the Responses API error type is "invalid_request_error"
