Feature: Per-key payload limits for long agent conversations

  Agent conversations grow with large tool results. An operator bounds
  them per key: a request over the limit is either refused with 413, or
  older tool results are replaced with a short placeholder and the
  gateway reports how many bytes it trimmed.

  @m13 @payload-limits
  Scenario: A tool result over the key's limit is refused in reject mode
    Given an API key whose payload limits are {"max_tool_result_bytes": 100, "action": "reject"}
    When the agent sends a conversation whose earlier tool result is 400 bytes
    Then the payload limit response status is 413
    And the payload limit error is "tool_result_too_large"

  @m13 @payload-limits
  Scenario: Older tool results are trimmed in trim mode
    Given an API key whose payload limits are {"max_tool_result_bytes": 100, "action": "trim", "keep_recent_turns": 1}
    When the agent sends a conversation whose earlier tool result is 400 bytes
    Then the payload limit response status is 200
    And the response reports trimmed bytes greater than 300

  @m13 @payload-limits
  Scenario: Screenshots over the key's image limit are refused in reject mode
    Given an API key whose payload limits are {"max_image_bytes": 4000, "action": "reject"}
    When the agent sends a conversation with two screenshots of 3000 bytes each
    Then the payload limit response status is 413
    And the payload limit error is "images_too_large"

  @m13 @payload-limits
  Scenario: Older screenshots are trimmed in trim mode
    Given an API key whose payload limits are {"max_image_bytes": 4000, "action": "trim", "keep_recent_turns": 1}
    When the agent sends a conversation with two screenshots of 3000 bytes each
    Then the payload limit response status is 200
    And the response reports trimmed bytes greater than 2900

  @m13 @payload-limits
  Scenario: A key without a message limit is held to the standard 100 messages
    Given an API key whose payload limits are {"action": "reject"}
    When the agent sends a conversation of 120 messages to "/v1/chat/completions"
    Then the payload limit response status is 413
    And the payload limit error is "too_many_messages"

  @m13 @payload-limits
  Scenario: A key may raise its message limit above 100
    Given an API key whose payload limits are {"max_messages": 150, "action": "reject"}
    When the agent sends a conversation of 120 messages to "/v1/chat/completions"
    Then the payload limit response status is 200

  @m13 @payload-limits
  Scenario Outline: The Anthropic Messages and Responses endpoints apply the same limits
    Given an API key whose payload limits are {"max_messages": 2, "action": "reject"}
    When the agent sends a conversation of 3 messages to "<path>"
    Then the payload limit response status is 413

    Examples:
      | path          |
      | /v1/messages  |
      | /v1/responses |
