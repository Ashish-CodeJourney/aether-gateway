Feature: Agent session tracing and runaway guards

  An agent marks every turn of one run with the same X-Aether-Session-Id.
  The gateway keeps a running total per session, lets an operator read
  the session back turn by turn, and stops a session that runs away.

  @m11 @sessions
  Scenario: Each turn reports the session's running cost and the session can be read back
    Given an API key for agent sessions
    When the agent sends 2 turns in session "trace-run-1"
    Then every turn succeeds
    And the second turn reports a session cost greater than the first
    And the operator sees session "trace-run-1" with 2 turns and the cost the agent was told
    And the session timeline for "trace-run-1" lists 2 requests for model "mock" in order

  @m11 @sessions @streaming
  Scenario: A streamed turn ends with its cost and the session's running cost
    Given an API key for agent sessions
    When the agent sends 1 turns in session "stream-run-1"
    And the agent streams a turn in session "stream-run-1"
    Then the streamed turn ends with a cost summary before the end-of-stream marker
    And the streamed turn's session cost is greater than the first turn's

  @m11 @sessions
  Scenario: A malformed session id is refused
    Given an API key for agent sessions
    When the agent sends a turn in session "not a valid id"
    Then the turn is rejected with status 400 and error "invalid_session_id"

  @m11 @sessions @runaway
  Scenario: A session that reaches its turn cap is stopped
    Given an API key for agent sessions
    And the operator caps sessions for that key at 2 turns
    When the agent sends 2 turns in session "turn-capped"
    Then every turn succeeds
    When the agent sends a turn in session "turn-capped"
    Then the turn is rejected with status 429 and error "session_turn_limit"
    And a turn in a different session "fresh-run" still succeeds

  @m11 @sessions @runaway
  Scenario: A session that reaches its spend cap is stopped
    Given an API key for agent sessions
    And the operator caps session spend for that key at "0.000001" USD
    When the agent sends 1 turns in session "big-spender"
    Then every turn succeeds
    When the agent sends a turn in session "big-spender"
    Then the turn is rejected with status 429 and error "session_budget_exceeded"

  @m11 @sessions @runaway
  Scenario: The same tool call repeated over and over is treated as a loop
    Given an API key for agent sessions
    When the agent sends a turn in session "looping" whose history repeats the same "get_weather" call 5 times
    Then the turn is rejected with status 429 and error "tool_loop_detected"
    And the gateway exposes a session rejection metric for "tool_loop_detected"
