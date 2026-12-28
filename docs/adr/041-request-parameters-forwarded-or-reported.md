---
title: "ADR-041: A request parameter is forwarded, reported as ignored, or refused"
slug: docs/adr/request-parameters-forwarded-or-reported
sidebar:
  order: 41
---

## Status

Accepted. Adds a format version to the cassettes of
[ADR-036](036-testkit-cassettes.md).

## Context

Issue #208. The chat completions API has optional parameters that not
every provider has: penalties, token biases, `seed`, `top_k`. The
gateway carried six of them and dropped the rest without a word. A
caller that set `frequency_penalty` got an answer and no sign that the
penalty had not been applied. What it did carry was not treated alike:
`bedrock-converse` refused `top_k` and `seed` with a `400`, while the
Anthropic adapters dropped `seed` silently. `aether-spring-ai` refused
the penalties of Spring AI's own portable options, because dropping them
silently was worse.

With failover this is more than an inconvenience. The same request can
be served by a provider that applies a parameter and, a minute later, by
one that does not.

## Decision

1. **Every parameter of a request is in one of three classes**, the same
   for every provider type.

   | Class | What happens | Parameters |
   |---|---|---|
   | Carried | Sent under the provider's own name when it has an equivalent. Otherwise left out and reported | `temperature`, `top_p`, `top_k`, `max_tokens`, `stop`, `seed`, `frequency_penalty`, `presence_penalty`, `logit_bias`, `parallel_tool_calls`, `reasoning_effort` |
   | Not carried | Never sent to any provider, always reported | `user`, `metadata`, `store`, `service_tier`, `prediction`, `verbosity`, `prompt_cache_key`, `safety_identifier`, `web_search_options`, and any field the gateway does not know |
   | Refused | `400 unsupported_parameter` naming the parameter and the providers, before quota is reserved | `n` above 1, `logprobs`, `top_logprobs`, `functions`, `function_call`, `audio`, audio in `modalities` |

   A provider that lacks an optional sampling parameter is no reason to
   fail a request. The refused ones are different: the caller asked for
   something the answer would have to contain, and would have to inspect
   the answer to find it missing.

2. **What "not carried" is for.** Prompts are screened for personal data
   before they leave the gateway, and `user`, `metadata` and unknown
   fields are not. A service tier changes the price, which the cost
   model would not know. Nothing stores responses. So these are not
   passed through, and there is no free-form map that would do it.

3. **The adapter declares its mapping.** `ProviderAdapter` gains
   `ignoredParameters(request)`. In the built-in adapters one
   declaration per provider produces both the request that is sent and
   the parameters that are reported, so the two cannot disagree. The
   answer can depend on the model: a provider's newer models may reject
   a parameter its older ones take. The default, for an adapter written
   before this decision, reports the parameters such an adapter cannot
   know about.

4. **Reporting.** The router asks the adapter for each attempt. The
   names, as the chat completions API writes them, are in:
   - the response header `X-Aether-Ignored-Parameters`, on calls,
     streams and cache hits, for the provider that answered;
   - `ProviderAttempt`, `Completion` and `StreamAttribution`, for users
     of the starter;
   - the Spring AI response metadata, `aether.ignored-parameters`;
   - a debug log line.

   A value that asks for the default (a penalty of 0, `n: 1`, `store:
   false`, `parallel_tool_calls: true`) asks for nothing. It is not
   reported when it is left out. A hosted model documented to take the
   parameter is still sent it, because its own default may differ. A
   server the operator chose (`openai-compatible`, `ollama`, `mock`) is
   not: some SDKs write `parallel_tool_calls: true` on every request with
   tools, and a server that rejects the field would fail requests that
   worked before. A llama.cpp server makes parallel calls only when told
   to, and an Ollama model can have a penalty of its own that a 0 would
   switch off; that needs an option on the route.

5. **Strict requests.** `X-Aether-Strict-Parameters: true`, or
   `GenerationOptions.withStrict(true)`, turns "left out and reported"
   into "not acceptable". The router passes over chain members that
   would ignore a parameter or change its value, so a provider further down the chain that
   supports them all serves the request, and answers
   `400 unsupported_parameter` when there is none. Lenient is the
   default.

6. **Values are mapped into the provider's range only where the provider
   documents a narrower one**, and never sent if the provider would
   reject them. Temperature is capped at 1 for Claude; Cohere's
   penalties are capped at 1, and a negative one is reported as ignored
   because Cohere has no such thing. Whether a parameter is ignored is
   decided from the value the caller sent, not from the capped one. The
   cap is in the guide and in the debug log, and for a strict request it
   counts as ignoring the parameter.

   **Rules for a model go by its full name.** On a hosted provider type
   whose models differ, a parameter the gateway did not send before this
   decision is sent only to models on an allow-list, each with the page
   on which the provider documents it. Every other name (an alias
   without a version, a model newer than the release, an Azure
   deployment) is sent exactly what it was sent before, and the rest is
   reported. No request that worked may start to fail because a provider
   now receives something new. Likewise a parameter that was always sent
   is only left out for a model documented as rejecting or disregarding
   it, never for a name that resembles one. Where a provider answers a
   name with another model, as the Gemini API does, the rule of the
   model that answers applies.

   The price is reach: an Azure deployment with a name of its own gets no
   penalties. Types that front a server the operator chose
   (`openai-compatible`, `ollama`, `mock`) have no model rules at all.
   Gemini on Vertex AI gets no penalties: its reference gives a range
   but names no model that takes them.

   The allow-list is data, `DocumentedParameters`: type, parameters,
   names and page. `DocumentedParametersTest` holds it written out a
   second time, with the patterns, so it cannot be widened by accident,
   and compares it with the table in the guide. `ModelParameterRulesTest`
   holds each rule with its page, and `NewlySentParametersTest` compares
   what is sent to a few hundred generated names with the list.

7. **Cache keys.** The new parameters are part of the exact-match key and
   of the semantic fingerprint. A request without them keeps the key it
   had, and so does one that sets them to the API's defaults: it could
   have been sent before, when they were dropped. The list of ignored parameters is stored with the cached answer,
   so a hit reports what the answer was generated without. For a strict
   request every parameter is part of the semantic fingerprint, because
   an answer generated with another temperature was not generated as
   asked. For lenient requests the older parameters stay out of it, as
   before.

8. **Batches.** A provider that reads the uploaded file itself gets every
   field as it was sent, and answers for it line by line. For a provider
   whose format the gateway translates to, the upload reports, refuses
   and honours strict as a chat request does, for the union of its lines.

9. **Cassette format version 2** stores the new parameters and what the
   recorded provider ignored. Whether a request was strict is not
   stored: it says where the gateway may send a request, not what the
   provider was asked. Version 1 files are read as before.

10. **One contract test holds the table.** It sends every parameter
    through every built-in adapter to a stub server and accepts either
    the provider's field on the wire or the parameter in the reported
    list. A provider type or a parameter missing from the table fails
    the test, and the table in the guide is compared with it.

## Consequences

- A caller can always tell from the response whether its parameters were
  applied, and can insist on it.
- `bedrock-converse` answers requests with `top_k` or `seed` that it used
  to refuse. Requests with `n` above 1, `logprobs` or `functions` are
  refused that used to get an answer without them.
- The mappings follow each provider's published reference. They have been
  tested against stub servers, not against the live APIs, and a provider
  that starts accepting a parameter is reported as ignoring it until its
  mapping is updated.
- An alias, a new model or a deployment whose name does not say which
  model it is works as before, but is not sent the newer parameters. A
  new model has to be added to the list.
- An explicit default and an absent value share a cache entry, although
  a server with another default may answer them differently.
- Raw uploads to a provider that reads the file itself are not checked:
  its errors appear in the batch's results.

## Alternatives considered

- **Refuse everything a provider lacks.** Honest, but a chain could then
  only use parameters that all its members share, and failover would
  turn a missing `seed` into an outage. It is available per request as
  strict.
- **Pass unknown fields through.** It would keep up with providers
  without a release, at the price of sending unscreened content and of
  a `400` from each provider that rejects fields it does not know.
