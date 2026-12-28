Feature: A request parameter reaches the provider, or the caller is told it did not

  @m19 @request-parameters
  Scenario: Penalties and token biases reach the provider
    When a client asks which parameters the provider received, sending "frequency_penalty":0.5,"presence_penalty":-0.5,"logit_bias":{"50256":-100},"seed":7
    Then the parameters response status is 200
    And the provider received "frequency_penalty=0.5"
    And the provider received "presence_penalty=-0.5"
    And the provider received "logit_bias={"50256":-100}"
    And no parameter is reported as ignored

  @m19 @request-parameters
  Scenario: Parameters the provider has no equivalent for are left out and named in a header
    When a client asks which parameters the provider received, sending "seed":7,"top_k":40,"user":"u-1"
    Then the parameters response status is 200
    And the provider received "seed=7"
    And the provider did not receive "top_k"
    And the parameters reported as ignored are "top_k,user"

  @m19 @request-parameters
  Scenario: A streamed response names them too
    When a client asks which parameters the provider received, sending "stream":true,"top_k":40
    Then the parameters response status is 200
    And the parameters reported as ignored are "top_k"

  @m19 @request-parameters
  Scenario: A strict request is refused instead
    When a client with strict parameters asks which parameters the provider received, sending "top_k":40
    Then the parameters response status is 400
    And the parameters error is "unsupported_parameter" naming "top_k"

  @m19 @request-parameters
  Scenario: Several answers are never silently reduced to one
    When a client asks which parameters the provider received, sending "n":2
    Then the parameters response status is 400
    And the parameters error is "unsupported_parameter" naming "'n'"

  @m19 @request-parameters
  Scenario Outline: A value the gateway cannot use is refused in the gateway's own error shape
    When a client asks which parameters the provider received, sending <field>
    Then the parameters response status is 400
    And the parameters error is "<code>" naming "<name>"
    And the parameters error has the problem fields and no OpenAI "error" object

    Examples:
      | field                       | code                  | name                |
      | "n":"1"                     | unsupported_parameter | 'n'                 |
      | "logit_bias":[]             | invalid_request       | logit_bias          |
      | "frequency_penalty":3       | invalid_request       | frequency_penalty   |
      | "parallel_tool_calls":"yes" | invalid_request       | parallel_tool_calls |
      | "stop":{"a":"b"}            | invalid_request       | stop                |

  @m19 @request-parameters
  Scenario: A fraction of a token is cut off, not refused
    When a client asks which parameters the provider received, sending "max_tokens":100.7,"seed":7.5
    Then the parameters response status is 200
    And the provider received "max_tokens=100"
    And the provider received "seed=7"
