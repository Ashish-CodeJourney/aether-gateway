Feature: Quota enforcement under concurrency

  @m3 @F5.5 @AC8
  Scenario: Exactly the quota limit succeeds under concurrent load
    Given an API key with a monthly token budget allowing exactly 50 requests of the test workload
    When 100 concurrent chat completion requests are sent using that key
    Then exactly 50 requests succeed
    And exactly 50 requests are rejected with status 429
    And each rejected response includes an "X-Aether-Quota-Remaining" header of "0"

  @m3 @F5.1
  Scenario: RPS token bucket rejects a burst above its rate
    Given an API key with an RPS limit of 5
    When 20 requests are sent within 1 second using that key
    Then at least one request is rejected with status 429

  @m3 @F5.2 @issue-254
  Scenario Outline: A client that disconnects before any answer does not keep its key's concurrency slot
    Given the primary provider sits on every request for 60 seconds
    And an API key that allows one request at a time
    When a client using that key asks the route "<route>" at "<path>" and disconnects after 400 milliseconds
    Then another request with that key succeeds within 5 seconds

    Examples:
      | route                | path                 |
      | impatient-chat       | /v1/chat/completions |
      | impatient-stream     | /v1/chat/completions |
      | impatient-chat       | /v1/messages         |
      | impatient-embeddings | /v1/embeddings       |
