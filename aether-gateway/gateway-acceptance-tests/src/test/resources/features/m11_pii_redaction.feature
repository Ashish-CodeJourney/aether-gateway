Feature: Reversible PII redaction per API key

  The echo route replies with whatever the provider was sent, so a reply
  shows exactly what crossed the provider boundary once the gateway's
  restoration step is taken out of the picture (mask mode).

  @m11 @pii
  Scenario: Redact mode hides PII from the provider and restores it for the client
    Given an API key whose PII policy is "redact"
    When that key sends "Please contact jane.doe@example.com today" to the "echo" route
    Then the PII-protected reply content is "Echo: Please contact jane.doe@example.com today"

  @m11 @pii
  Scenario: Mask mode shows the provider only ever received placeholders
    Given an API key whose PII policy is "mask"
    When that key sends "Card 4111 1111 1111 1111 and key AKIAIOSFODNN7EXAMPLE" to the "echo" route
    Then the PII-protected reply content is "Echo: Card [CREDIT_CARD_1] and key [SECRET_1]"

  @m11 @pii
  Scenario: Only the categories enabled on the key are acted on
    Given an API key whose PII policy is "mask" for categories "IP_ADDRESS"
    When that key sends "Host 10.20.30.40 owned by ops@example.com" to the "echo" route
    Then the PII-protected reply content is "Echo: Host [IP_ADDRESS_1] owned by ops@example.com"

  @m11 @pii
  Scenario: Block mode refuses a request carrying PII without echoing the value
    Given an API key whose PII policy is "block"
    When that key sends "My SSN is 123-45-6789" to the "echo" route
    Then the PII-protected response is a 400 "pii_detected" error
    And the PII-protected response does not mention "123-45-6789"

  @m11 @pii
  Scenario: A cached reply is restored with the second caller's own values, never the first's
    Given an API key whose PII policy is "redact"
    When that key sends "Reach me at first.person@example.com re pii-cache" to the "echo" route
    And that key sends "Reach me at second.person@example.com re pii-cache" to the "echo" route
    Then the PII-protected reply was served with cache outcome "EXACT_HIT"
    And the PII-protected reply content is "Echo: Reach me at second.person@example.com re pii-cache"

  @m11 @pii
  Scenario: A streamed reply has its placeholders restored
    Given an API key whose PII policy is "redact"
    When that key streams "Ping 10.1.2.3 or call +1 415-555-0132 now" to the "echo" route
    Then the streamed PII-protected content is "Echo: Ping 10.1.2.3 or call +1 415-555-0132 now"
