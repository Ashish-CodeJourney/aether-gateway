---
title: "Redis key schema"
---

Reference for every Redis key the gateway reads or writes. Shared
contract across `gateway-quota`, `gateway-cache`, and
`gateway-router` (the circuit breaker hint). Kept in sync with the actual implementation; if a key's shape changes,
update this file in the same change.

| Key | Type | Purpose | TTL | Written by | Read by |
|---|---|---|---|---|---|
| `q:rps:{keyId}` | Hash (`tokens`, `last_refill`) | Token bucket state for per-key RPS limiting | 2x the bucket's window | `gateway-quota` Lua script | `gateway-quota` Lua script |
| `q:tokens:{keyId}:{yyyyMM}` | String (counter) | Monthly token consumption for budget enforcement | 40 days | `gateway-quota` (on reservation and reconciliation) | `gateway-quota` (on budget check) |
| `q:reserved:{q:tokens:{keyId}:{yyyyMM}}:{requestId}` | String (reserved token count) | A request's estimate, counted in the monthly counter named in the key, until it is settled (ADR-006) | 40 days; deleted when settled | `budget_reserve.lua` | `budget_reconcile.lua` |
| `q:settled:{q:tokens:{keyId}:{yyyyMM}}:{requestId}` | String (`1`) | The request was settled or given up: a repeated command does nothing | 10 minutes | `budget_reconcile.lua` | `budget_reserve.lua`, `budget_reconcile.lua` |
| `q:slots:{q:conc:{keyId}}` | Sorted set (request IDs by deadline, epoch milliseconds) | In-flight requests for the concurrency cap | At least until the last deadline | `concurrency_acquire.lua`, `concurrency_renew.lua`, `concurrency_release.lua` | `concurrency_acquire.lua` |
| `q:conc:{keyId}` | Set (request IDs) | The same, of gateways up to 1.6.0. Only counted, never written | 5 minutes after the last request such a gateway admitted | gateways up to 1.6.0 | `concurrency_acquire.lua` |
| `cb:{keyId:customerId}:{yyyyMM}:spent` | String (micro-dollars) | What a customer spent this month under a key (ADR-021) | 40 days | `customer_budget_charge.lua` | `customer_budget_reserve.lua` |
| `cb:{keyId:customerId}:{yyyyMM}:reserved` | Hash (request ID to `micros:deadline`, epoch seconds) | What requests in flight hold of the customer's budget | 40 days; each entry has its own deadline | `customer_budget_reserve.lua`, `customer_budget_renew.lua` | `customer_budget_reserve.lua` |
| `cb:{keyId:customerId}:{yyyyMM}:charged:{chargeId}` | String (`1`) | The charge was applied: a repeated command does nothing | 10 minutes | `customer_budget_charge.lua` | `customer_budget_charge.lua` |
| `sess:{keyId}:{sessionId}` | Hash (`turns`, `tokens`, `cost_micros`) | Running totals of one agent session, checked against the key's session caps | 24 hours, refreshed on every turn | `gateway-quota` (`session_admit.lua` on admission, `session_usage.lua` once the turn's cost is known) | `gateway-quota` (`session_admit.lua`) |
| `q:alert:{keyId}:{yyyyMM}:{alertId}` | String (`1`) | Marks a budget alert (`usage-50`, `forecast-exceeds`, ...) as already delivered this month | 40 days | `gateway-quota` `RedisBudgetAlertDedupe` (`SET NX`) | `gateway-quota` (deleted again if delivery fails) |
| `cb:hint:{provider}:{model}` | String (state marker) | Advisory circuit breaker hint, fast-open only (ADR-004) | 30 seconds | `gateway-router` (on local breaker OPEN transition) | `gateway-router` (other replicas, to accelerate their own open) |
| `cache:exact:{ns}:{hash}` | String (JSON response body) | Hot exact-match cache ahead of Postgres | route TTL | `gateway-cache` | `gateway-cache` |
| `cfg:routing:version` | String (integer counter) | Config generation counter for hot reload (F2.7) | none (persists until changed) | `gateway-router` (on reload) | `gateway-router` (to detect stale in-memory policy, if polling is used) |

## Notes

- The token bucket (`q:rps:{keyId}`) is read, refilled, checked, and
  decremented in a **single Lua script**, never as separate round trips;
  doing it as three calls is a race under concurrent load, and the
  quota subsystem's biggest correctness risk.
- Every key a script touches is passed to it in `KEYS`, and all keys of
  one script are in one hash slot of a Redis Cluster: the braces around
  `q:tokens:...`, `q:conc:...` and `{keyId:customerId}` are literal, a
  hash tag. (Other braces in this table are placeholders.)
- `q:reserved` keys are requests in flight, plus what killed gateways left:
  their estimates stay counted in `q:tokens` for the month, and the key is
  the record of that. It lives as long as the counter.
- Deadlines of slots and customer-budget holds are by the clock of Redis,
  the same for every gateway. They lie one lease (`aether.quota.lease`)
  ahead and are moved while the request runs. Members whose deadline has
  passed are removed by the next request that is admitted, refused or ends.
- `cb:hint:{provider}:{model}` may only ever be used to open a breaker
  faster (fast-open). It must never be read to justify closing a breaker;
  only local, direct recovery evidence may do that (ADR-004).
- `sess:{keyId}:{sessionId}` is compared with the session caps and its
  `turns` incremented in the **same** Lua script, so concurrent turns of
  one session cannot both pass a `max_turns` check. Cost is stored in
  integer micro-dollars (`cost_micros`), the precision of
  `request_log.cost_usd`; a spend cap is rounded up to whole micro-dollars
  before the comparison. If Redis is unreachable the turn is rejected
  with `session_store_unavailable` (ADR-005).
- `cfg:routing:version` is reserved in the schema but not currently
  written or read by the gateway: each replica reloads its own routing
  policy on `POST /admin/routes/reload` (or a restart).
