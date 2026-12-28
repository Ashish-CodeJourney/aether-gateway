---
title: "ADR-042: An answer carries what it takes to price it"
slug: docs/adr/answer-carries-its-cost-inputs
sidebar:
  order: 42
---

## Status

Accepted (2026-12-28).

## Context

Issue #200. An application on the starter could not tell what an answer
cost without three things of its own: a `ProviderAttemptObserver` that
remembered which attempt had served, because that was the only place the
upstream model appeared; a price list, because the starter has none unless
`aether.cost-model.location` is set; and the arithmetic, including what to do
when a price is missing. The observer was not documented, and one that threw
failed the request.

The model matters because prices are listed by the model the chain member
names in `routing.yaml`. The response's own `model` is what the provider
reports, often a dated snapshot that no price list has.

## Decision

1. **The answer names the served model.** `Completion` and
   `StreamAttribution` gain `servedModel` (the chain member's model, the name
   `EmbeddingOutcome.Success` already uses) and `cacheHit`;
   `StreamAttribution` also gains the usage, filled in when the chunk that
   carries it passes. The older constructors stay and leave the new parts
   empty. `cacheHit` is never set by the router, which has no cache; it is
   there for the code that keeps answers, through `fromCache(...)`.

2. **One call prices it.** `CostEstimator` in `aether-gateway-core` takes a
   `CostModelPort` and prices a completion, a stream or an embedding with
   `CostCalculator`, the arithmetic the gateway bills with.

3. **An unknown cost is a value of its own.** `CostEstimate` is `Estimated`,
   `CacheHit` or `Unknown` with a reason. `amountUsd()` is empty for an
   unknown cost, never zero, and a sum with an unknown part is unknown. No
   usage at all, or zero prompt and zero completion tokens, counts as not
   reported: several adapters write zeros when the provider sent nothing, and
   no real call uses no tokens.

4. **Money is `BigDecimal`, in US dollars**, with the unit in the name
   (`usd`, `amountUsd`). This is the type the cost model already uses; prices
   per million tokens divide exactly in decimal, and binary rounding would
   show as soon as costs are summed.

5. **The gateway's price list is in the library.** The build copies the
   repository's `cost-model.yaml` into the `aether-gateway-observability`
   jar, so there is one list and nothing to keep in step. In the starter an
   application's file is asked first and the built-in list prices what it
   leaves out. The gateway server is unchanged: its file is the whole list,
   because an operator deploys and reviews that file.

6. **An observer cannot fail a request.** The router logs what an observer
   throws and carries on. An observer is for watching attempts, and an error
   in a log statement should not cost the caller an answer, or leave a
   bulkhead slot or a circuit breaker waiting.

7. **The gateway prices by the served model too.** It used to look the
   price up by the serving provider's name, which picked the wrong model on a
   route that lists one provider twice. An answer that does not name its
   model is still priced the old way. An entry named after the route alias
   prices a model that has none of its own, as before, because routes that
   fail over between vendors rely on it: the vendors have different ids for
   one model. The exception is an alias that names another model the same
   provider has on the route. Using it would bring the wrong price back, so
   that request is unpriced and flagged.

8. **An incomplete price is no price.** An entry whose input or output price
   is missing, or that has a negative price, used to count as zero or below.
   Now it prices only the calls whose prices it has: an embedding needs the
   input price alone (`CostModelPort.inputOnlyPricingFor`). For any other
   call its model is unpriced, in the gateway and in `CostEstimator`, and the
   load logs a warning. It is not a load error, because files with such
   entries are deployed. Nothing stands in for the entry, neither a `"*"`
   entry nor the built-in list: a price the operator did not mean would hide
   the mistake.

## Consequences

- An application that sets no price file now has a `CostModelPort` bean, and
  one that sets a file gets built-in prices for the models it left out. To
  have only its own prices it defines its own `CostModelPort` bean.
- Built-in prices are the vendors' list prices as of the release. They age
  between releases, and a negotiated rate has to be configured.
- Prices are looked up by provider name and model. Most entries apply to any
  provider name; a few are listed for one name only, and a provider named
  differently in `routing.yaml` has no price for those models.
- A cache hit still costs nothing, and its savings are valued at the route's
  first model: stored answers do not say which model gave them.
- `CostEstimator` prices the answer that was served. Attempts that failed are
  not in it; a provider may still bill some of them.
- Records with more components: code that takes `Completion` or
  `StreamAttribution` apart with a record pattern has to add the new ones.
  Code that calls constructors and accessors does not change.

## Alternatives considered

- **Only documenting the observer.** It would have left every application
  writing the same class and the same price list.
- **A cost on the answer itself.** The router would need the price list, and
  the answer would freeze an estimate; the gateway, which applies batch and
  service-tier rates, would then have two numbers.
- **`Optional<BigDecimal>` alone.** It cannot tell a cache hit from a free
  model, nor say why a price is missing.
