Feature: Per-customer monthly budgets

  A team serving many end customers through one key caps each customer's
  monthly spend. A customer at its budget is refused with 429 before any
  provider call; other customers on the same key are unaffected, and
  requests that name no customer behave exactly as before.

  @customer-budgets
  Scenario: One customer at its budget does not block another on the same key
    Given an API key whose customers have a default monthly budget of 0 dollars and "globex" has 100 dollars
    When the key sends a chat completion for customer "acme"
    Then the customer budget response status is 429
    And the customer budget error is "customer_budget_exceeded"
    When the key sends a chat completion for customer "globex"
    Then the customer budget response status is 200

  @customer-budgets
  Scenario: A request without a customer is not limited by customer budgets
    Given an API key whose customers have a default monthly budget of 0 dollars and "globex" has 100 dollars
    When the key sends a chat completion without a customer
    Then the customer budget response status is 200
