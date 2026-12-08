Feature: Anthropic SDK clients talk to the gateway through the native Messages API

  @m11 @anthropic-messages
  Scenario: A non-streaming Messages request authenticated with x-api-key gets an Anthropic-shaped reply
    Given the mock provider has no configured delay
    And an Anthropic client holds a valid gateway API key
    When the Anthropic client sends a Messages request for model "mock"
    Then the Messages response status is 200
    And the reply is an assistant message whose first text block starts with "Mock response for model mock"
    And the reply stopped with reason "end_turn" and reports token usage
    And the Messages response carries the gateway's cost and cache headers

  @m11 @anthropic-messages
  Scenario: A streaming Messages request relays Anthropic server-sent events
    Given the mock provider has no configured delay
    And an Anthropic client holds a valid gateway API key
    When the Anthropic client streams a Messages request for model "mock"
    Then the stream opens with "message_start" then "ping"
    And the stream's text deltas reassemble to text starting with "Mock streaming response for model mock"
    And the stream closes with "message_delta" then "message_stop"
    And the stream's message_delta reports non-zero input and output tokens

  @m11 @anthropic-messages
  Scenario: A Messages request offering a tool gets a tool_use block back
    Given the mock provider has no configured delay
    And an Anthropic client holds a valid gateway API key
    When the Anthropic client offers the "get_weather" tool in a Messages request
    Then the Messages response status is 200
    And the reply stopped with reason "tool_use" and calls "get_weather" with input {"location":"mock-city"}

  @m11 @anthropic-messages
  Scenario: An invalid Messages request is refused with an Anthropic error
    Given an Anthropic client holds a valid gateway API key
    When the Anthropic client sends a Messages request with no messages
    Then the Messages response status is 400
    And the Messages error type is "invalid_request_error"

  @m11 @anthropic-messages
  Scenario: A Messages request whose body is not JSON is refused with an Anthropic error
    Given an Anthropic client holds a valid gateway API key
    When the Anthropic client sends a Messages request whose body is not JSON
    Then the Messages response status is 400
    And the Messages error type is "invalid_request_error"

  @m11 @anthropic-messages
  Scenario: A chat completion whose body is not valid JSON keeps the gateway's own error format
    Given the gateway is running with the mock provider configured
    When a client sends a chat completion request whose body is not valid JSON
    Then the response status is 400
    And the response body is not an Anthropic error

  @m11 @anthropic-messages
  Scenario: Counting tokens on a route with no provider-side counting returns a signalled estimate
    Given an Anthropic client holds a valid gateway API key
    When the Anthropic client counts the tokens of a Messages request for model "mock"
    Then the Messages response status is 200
    And the reply reports a positive input token count
    And the token count is marked as "estimate"
