---
title: "ADR-006: Reservation and reconciliation for token quotas"
slug: docs/adr/reservation-and-reconciliation-for-token-quotas
sidebar:
  order: 6
---

## Context

Monthly token budget enforcement (F5.2) needs to know, before dispatching
a request to a provider, whether the key has enough budget left. But
output token count is fundamentally unknown until the provider's response
completes; a request could be approved against remaining budget and then
consume far more (or less) than expected, allowing a client to exceed
budget by racing several large requests before any of them reconcile.

## Decision

Reserve a pessimistic estimate of total token cost at request time
(input tokens, known exactly, plus a configured worst-case output-token
assumption), write it to `q:reserved:{requestId}` (Redis string, 5-minute
TTL per PRD section 12.2), and count the reservation against the monthly
budget check immediately, before dispatch. On completion, replace the
reservation with actual usage: adjust the monthly counter
(`q:tokens:{keyId}:{yyyyMM}`) by the difference between the reservation
and the real token count, then delete the reservation key. If a request
fails or crashes before reconciliation runs, the reservation's 5-minute
TTL is the safety net that prevents a permanently stuck over-reservation.
(Changed: see [the revision](#revision-december-2026-nothing-depends-on-a-keys-expiry) below.)

## Consequences

- Every request that passes the budget check has already had its
  worst-case cost counted against the budget, so concurrent requests
  cannot collectively overshoot budget between check and reconciliation.
- The monthly counter can be transiently pessimistic (reserved but not
  yet reconciled), which is the intended trade: better to briefly
  under-report remaining budget than to allow over-issue.
- The reservation TTL must actually be set on every write path, not just
  the happy path; this is called out explicitly as the top risk for
  Phase 06 (M3).
- Reconciliation arithmetic (reservation minus actual, applied as a delta
  to the monthly counter) is pure math and unit-testable without Redis;
  the atomicity of the underlying Redis operations is proven separately
  by the Lua script and its integration tests.

## Revision, December 2026: nothing depends on a key's expiry

Issue #274. The five-minute expiry was meant as crash safety, but did not
work as such, and it broke requests longer than five minutes.

What each key turned out to be for:

- **The monthly counter** holds usage and estimates together. Nothing ever
  took an unsettled estimate out of it again: the expiry of the reservation
  key only removed the *record* of what to take out. A gateway that dies
  leaves its estimates counted until the month ends, with or without it.
- **The reservation key** therefore protected nothing by expiring. A
  request that settled after its expiry was charged its usage on top of
  its estimate, and one that had used nothing got nothing back.
- **The set of concurrency slots** had one expiry for all its members,
  renewed by every admitted request. On a busy key a leaked slot never went.

### Decision

1. **The gateway remembers what it reserved.** Only the process that
   admitted a request settles it, exactly once, so `RedisMonthlyBudget`
   keeps the estimate and the month of each request in flight and passes
   them to the settling script. The reservation in Redis is still read
   first, and lives as long as the counter, 40 days. If it is gone all the
   same (evicted, deleted), what the gateway remembers takes its place, up
   to what the counter holds.
2. **A mark makes settling idempotent.** The settling script first sets
   `q:settled:...`, and does nothing if it was there. It is needed because
   the Redis client sends a command again when its connection breaks before
   the answer: without a mark, usage was charged twice. The two deliveries
   of one command are at most the client's timeout apart (one minute unless
   configured) plus the time a broken connection's packets linger, so the
   mark is kept for ten minutes. It need not outlive the request: it is
   written when the request ends. Kept for longer it would only cost memory,
   as every request leaves one.
3. **Reserving is idempotent, and given up when its outcome is unknown.** A
   repeated reservation finds its own key and takes nothing. When Redis does
   not answer in time the request is refused (ADR-005) at once, and a
   settlement with a usage of zero follows in the background, retried for
   over a minute. It takes back what there is and leaves the mark, so
   a reservation that reaches Redis even later takes nothing.
4. **A request is charged to the month it began in.** Its estimate was
   checked against that month's budget. Before, one that ran over midnight
   UTC on the first was settled against the new month: its estimate stayed
   in the old one, and the difference, often negative, went to the new one.
   Usage that nothing was reserved for, such as the settlement of a batch
   (ADR-025), belongs to the month in which it is reported.
5. **Every slot has a deadline of its own, renewed while its request
   runs.** A sorted set scored by deadline, on the clock of Redis, replaces
   the set. Members past their deadline are removed before counting. The
   deadline lies one lease ahead (`aether.quota.lease`, five minutes), and
   `QuotaHolds`, which knows every request in flight, renews four times per
   lease. A request shorter than a quarter of the lease costs no extra call.

### Alternatives

- *A reservation or slot that lives until the request's own deadline plus a
  margin.* There is no such deadline. The request limit of a stream ends
  with its first chunk; after that only silence is bounded, so a stream may
  run for hours. Limits also differ per route and can change on a reload,
  after the slot was taken. And a deadline long enough for every request
  keeps a leaked slot as long, where a lease frees it in minutes.
- *Renewing the reservation key too.* Pointless: its expiry served no
  purpose, and settling would still have depended on a renewal having
  succeeded in time.
- *No mark: "the reservation is gone" means "it was settled".* Costs no
  memory, but an evicted reservation would then never be settled, and usage
  of keys without a budget has no reservation to go by.

### Consequences

- A settled request leaves one small key for ten minutes, the mark of its
  tokens. One of a customer with a budget (ADR-021) that cost something
  leaves a second, the mark of its charge. At 100 requests per second that
  is 60,000 keys, or 120,000.
- A counter that Redis lost while a reservation in it survived goes below
  zero when that is settled. Redis 5 is the oldest that runs the scripts.
- Renewals go out in batches, by key and by customer, side by side, in
  rounds that end after an eighth of the lease. A round that is too slow
  leaves out different requests each time.
- A hold that some path forgets to settle is renewed for as long as its
  gateway runs; `aether_gateway_quota_oldest_hold_seconds` shows it.
- If Redis cannot be reached for longer than the lease, the slots of
  requests that ran through the outage can stop counting, and their key can
  exceed its limit by as many. They are not taken again: a renewal that did
  so could revive the slot of a request that has just ended.
- Gateways up to 1.6.0 keep slots in `q:conc:{keyId}`. The new key has
  another name, and new gateways count the old set as well, without ever
  extending it. While both kinds run, old gateways do not see the new
  ones' slots, so a key can have up to twice its limit in flight. A few
  minutes after the last old gateway is gone the old set has expired.
- The lite stores follow the same rules. They have no answers to lose, so
  they need no mark: a call has either happened or failed.
