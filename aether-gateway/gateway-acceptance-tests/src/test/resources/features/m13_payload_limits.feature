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
