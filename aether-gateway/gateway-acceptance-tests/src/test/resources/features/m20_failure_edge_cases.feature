Feature: Provider failures that do not look like failures

  A provider can answer 200 and fail afterwards, end a stream early,
  block content, refuse the gateway's key or answer with a status HTTP
  has no name for. None of these is passed on as a normal answer.

  @m20 @issue-194
  Scenario: An error in place of the first chunk fails over
    Given the primary provider answers with the failure "stream_error"
    When a client streams a chat completion from the edge case route "edge-first-chunk"
    Then the edge case request was served by "mock-fallback"

  @m20 @issue-194
  Scenario Outline: A stream that breaks after it started ends with the error event
    Given the primary provider sends 2 chunks and then <breaks>
    When a client streams a chat completion from the edge case route "<route>"
    Then the stream ends with the error "<code>" and is not reported as complete

    Examples:
      | breaks                      | route          | code                     |
      | fails with "stream_error"   | edge-mid-error | provider_error           |
      | ends without a last chunk   | edge-truncated | provider_connection_lost |
      | fails with "content_filter" | edge-mid-block | content_filtered         |

  @m20 @issue-194
  Scenario: Content the provider blocks is not taken to another provider
    Given the primary provider answers with the failure "content_filter"
    When a client asks for a chat completion from the edge case route "edge-block"
    Then the edge case request failed with status 400 and error code "content_filtered"

  @m20 @issue-194
  Scenario Outline: A provider that refuses the gateway's key is passed over
    Given the primary provider answers with the failure "<status>"
    When a client asks for a chat completion from the edge case route "<route>"
    Then the edge case request was served by "mock-fallback"

    Examples:
      | status | route    |
      | 401    | edge-401 |
      | 403    | edge-403 |

  @m20 @issue-194
  Scenario: A status HTTP has no name for follows the same rule as any other
    Given the primary provider answers with the failure "520"
    When a client asks for a chat completion from the edge case route "edge-520"
    Then the edge case request was served by "mock-fallback"
    Given the primary provider answers with the failure "499"
    When a client asks for a chat completion from the edge case route "edge-499"
    Then the edge case request failed with status 499 and error code "provider_error"
