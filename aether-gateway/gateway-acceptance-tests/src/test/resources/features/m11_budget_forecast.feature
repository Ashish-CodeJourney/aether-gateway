Feature: Month-end budget forecast per API key

  @m11 @budget-forecast
  Scenario: An operator reads a key's projected month-end usage
    Given an API key with a monthly token budget of 1000000 tokens
    When that key sends a chat completion that is not served from cache
    Then the admin forecast for that key reports usage to date greater than zero
    And the forecast projects at least the usage to date by month end
    And the forecast reports a token budget of 1000000

  @m11 @budget-forecast
  Scenario: Forecasts are admin-only
    Given an API key with a monthly token budget of 1000000 tokens
    When that key is used to read its own forecast
    Then the forecast request is refused with 401 or 403
