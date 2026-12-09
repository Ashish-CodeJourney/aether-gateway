Feature: Per-key spend anomaly alerts

  A sudden spend spike on a key should be noticed as it happens, not when
  a budget is hit. An operator watches a key with an anomaly action; a
  spike over the key's floor and baseline fires one alert, and in block
  mode pauses the key until an operator unpauses it.

  @spend-anomaly
  Scenario: A spike in block mode fires one alert and pauses the key
    Given an API key watched for spend anomalies with action "block" and a floor of 0.00001 USD
    When the key sends 3 chat completions
    Then the key's spend anomaly state shows 1 alert and the key paused
    And the last spend anomaly response status is 429 with error "key_paused_anomaly"
    When an operator unpauses the key
    And the key sends 1 chat completion
    Then the last spend anomaly response status is 200

  @spend-anomaly
  Scenario: A spike in alert mode fires one alert and keeps serving
    Given an API key watched for spend anomalies with action "alert" and a floor of 0.00001 USD
    When the key sends 3 chat completions
    Then the key's spend anomaly state shows 1 alert and the key not paused
    And the last spend anomaly response status is 200
