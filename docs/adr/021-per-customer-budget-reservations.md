---
title: "ADR-021: Per-customer dollar budgets reserve by request id, charge by actual cost"
slug: docs/adr/per-customer-budget-reservations
sidebar:
  order: 21
---

## Context

Issue #109 lets one API key cap what each of its end customers
(`X-Aether-Customer-Id`) spends per UTC month, in dollars. The key's own
budget (ADR-006) is in tokens and is reserved up front and reconciled with
actual tokens, so concurrent requests cannot jointly overrun it. A
customer budget needs the same guarantee, but in dollars, and the chat
path has many exits (cache hits, PII and tool-result refusals, streaming,
provider failures) where the request finishes. Threading an estimate
through every exit to reconcile it against the actual cost would touch
every one of them.

## Decision

1. **Two counters per customer per month:** money already *spent*, and a
   set of in-flight *reservations* keyed by request id. Admission is
   atomic: refuse when `spent >= limit` or `spent + reserved + estimate >
   limit`, otherwise record the reservation. In Redis this is one Lua
   script (`customer_budget_reserve.lua`) over the spent counter and a hash
   of reservations; in memory, one lock.
2. **Release and charge are separate.** Every place that already releases
   the key's quota reservation (success, failure, cache hit, streaming end)
   also releases the customer reservation by request id; releasing is
   idempotent. The actual cost is added to *spent* where the request log
   entry is written, which already knows the cost. Between the two a
   request can briefly count twice, which only makes admission more
   conservative.
3. **Self-healing reservations.** A Redis reservation stores its own expiry
   (five minutes; renewed while the request runs, see the revision below)
   and expired ones are dropped on the next admission, so a
   gateway that dies mid-request cannot leave a customer blocked for the
   rest of the month.
4. **Estimates are pessimistic but cheap.** A chat request reserves its
   pessimistic token estimate priced at the route's primary model's output
   price; unpriced models reserve $0 and are still stopped once spend
   reaches the limit. Embeddings and batches reserve $0: their cost is small
   or only known when results are billed.
5. **Only customers with a budget are counted.** Spend is recorded only
   when the key has a budget that applies to the customer, so high-cardinality
   customer ids do not grow Redis or memory for keys that never use budgets.
   Reporting what a customer spent stays with the request log
   (`groupBy=customer`), which is the source of truth.

## Consequences

- A customer can overshoot its budget by at most the cost of requests that
  were admitted while it was still under (bounded by the estimates, or by
  one request's cost for unpriced models and embeddings).
- Lite mode keeps spend in memory and rebuilds it at startup from the SQLite request log (current UTC month); the budgets
  themselves persist in SQLite.
- Budget storage uses Flyway V21 / LiteSchema 18 (`api_key_customer_budget`,
  with `'*'` as the default row, which no valid customer id can collide
  with). The same migration adds `customer_id`/`feature_id` to `batch_job`
  so a batch's billed results keep the attribution it was created with.

## Revision, December 2026: held for as long as the request runs

Issue #274. A reservation's five minutes also ended for requests that were
still running: from then on they were not counted, and concurrent requests
could overrun the budget together. Changes:

- The gateway renews the reservation while the request runs, together with
  its concurrency slot ([ADR-006](006-reservation-and-reconciliation-for-token-quotas.md)),
  in Redis and in memory. The in-memory store, which kept reservations for
  ever, now drops those that are not renewed as well.
- The gateway remembers where a request's reservation is, so the pointer key
  `cb:reservation:{requestId}` is gone. Its hash slot differed from the
  budget's, so on a Redis Cluster no customer budget could work.
- A charge is applied once even when the Redis client sends it twice.

A cost is still charged to the month in which it is reported, unlike tokens,
which are charged to the month the request began in. The request log dates
the cost the same way, and it is the source of truth for what a customer
spent: reports add it up by month, and lite mode rebuilds the counters from
it. A reservation that is open at midnight UTC on the first does not count
against the new month, so the new month can be overrun by those requests.
