Feature: The gateway serves without its embedding model

  A full-mode gateway that cannot load the semantic cache's embedding
  model still starts. Routes with a semantic cache serve exact matches
  only, health and metrics report the state, and semantic matching turns
  on by itself once the model can be loaded (ADR-040). An operator who
  would rather not start without it says so with
  aether.cache.semantic.required.

  Each scenario starts a second gateway over the same Postgres, Redis
  and routing policy, with an empty embedding model directory. Lite mode
  has no embedding model, so the scenarios are skipped there.

  @m18 @issue-217 @requires-semantic-cache
  Scenario: A gateway that cannot load its embedding model serves chat, reports it and recovers
    Given a second gateway is started with an empty embedding model directory
    Then the second gateway is ready
    And the second gateway reports its semantic cache as "unavailable"
    And the second gateway's metrics report the semantic cache as "unavailable"
    When a client asks the second gateway "What is the capital of Denmark?"
    Then the second gateway answers with cache status "MISS"
    When a client asks the second gateway "What is the capital of Denmark?"
    Then the second gateway answers with cache status "EXACT_HIT"
    When a client asks the second gateway "Can you tell me Denmark's capital city?"
    Then the second gateway answers with cache status "MISS"
    When the embedding model files are put in that directory
    Then the second gateway reports its semantic cache as "ready"
    And the second gateway's metrics report the semantic cache as "ready"
    When a client asks the second gateway "What is the capital of Finland?"
    And a client asks the second gateway "Can you tell me Finland's capital city?"
    Then the second gateway answers with cache status "SEMANTIC_HIT"

  @m18 @issue-217 @requires-semantic-cache
  Scenario: A gateway that requires the semantic cache does not start without its embedding model
    When a second gateway that requires the semantic cache is started with an empty embedding model directory
    Then the second gateway exits without serving a request
