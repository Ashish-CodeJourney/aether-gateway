Feature: Encrypted provider credentials

  @m16 @provider-credentials
  Scenario: A stored provider credential is never returned by the admin API
    When an operator stores provider credential "team-a-openai" with secret "sk-acceptance-secret-111"
    Then the credential response has status 201 and does not contain "sk-acceptance-secret-111"
    When an operator lists provider credentials
    Then the credential response has status 200 and does not contain "sk-acceptance-secret-111"
    And the credential response lists "team-a-openai"

  @m16 @provider-credentials
  Scenario: A provider credential can be rotated and deleted
    Given an operator has stored provider credential "team-b-groq" with secret "sk-acceptance-secret-222"
    When an operator rotates provider credential "team-b-groq" to "sk-acceptance-secret-333"
    Then the credential response has status 200 and does not contain "sk-acceptance-secret-333"
    When an operator deletes provider credential "team-b-groq"
    Then the credential response has status 204 and does not contain "sk-acceptance-secret"

  @m16 @provider-credentials
  Scenario: An API key brings its own stored provider credential
    Given an operator has stored provider credential "team-c-openai" with secret "sk-acceptance-secret-444"
    And an API key for team C
    When an operator maps team C's key to provider credential "team-c-openai" for provider "mock"
    Then the credential response has status 200 and does not contain "sk-acceptance-secret-444"
    When an operator maps team C's key to provider credential "no-such-credential" for provider "mock"
    Then the credential response has status 400 and does not contain "sk-acceptance-secret"
