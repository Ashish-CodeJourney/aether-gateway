Feature: Per-key IP allowlists

  A leaked key should be useless from anywhere but the networks it was
  issued for. An operator gives a key a list of addresses or CIDR blocks;
  a request from any other address is refused with 403 before quota is
  checked or a provider is called.

  @ip-allowlist
  Scenario: A request from outside the key's allowlist is refused before quota
    Given an API key with a monthly token budget of 1 whose IP allowlist is "203.0.113.0/24"
    When the key sends a chat completion
    Then the IP allowlist response status is 403
    And the IP allowlist error is "ip_not_allowed"

  @ip-allowlist
  Scenario: A request from inside the key's allowlist is served
    Given an API key whose IP allowlist is "0.0.0.0/0,::/0"
    When the key sends a chat completion
    Then the IP allowlist response status is 200
