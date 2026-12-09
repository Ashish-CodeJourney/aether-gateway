---
title: "ADR-019: Ed25519-signed receipts over a hand-built canonical JSON form"
slug: docs/adr/signed-receipts
sidebar:
  order: 19
---

## Context

Issue #108 asks for a receipt on every response that finance and customers
can check independently: what a request cost, what it would have cost
without the gateway, and which optimisations made the difference. A
receipt is only useful if a third party can tell it was not altered, and
if receipts issued before a key change still check out afterwards.

## Decision

1. **Ed25519, from the JDK.** `java.security` has supported Ed25519 since
   Java 15, so `gateway-core` signs and verifies with no new dependency and
   keeps its "JDK only" rule. Signatures are small (64 bytes) and fast, and
   every mainstream language has a verifier.
2. **The signed bytes are a canonical JSON form built by hand.** Keys are
   sorted, there is no whitespace, absent values are `null`, strings are
   escaped per RFC 8259 and money is a decimal string. A Jackson-serialised
   record would depend on mapper configuration (naming strategy, number
   formatting, null inclusion) that another part of the gateway could change
   without anyone noticing that every signature had broken. The emitted
   receipt is the canonical form plus `signature` and `signing_key_id`
   appended, so a verifier strips those two fields and checks the rest
   byte for byte; it never has to re-serialise.
3. **A key ring, not a single key.** One key is active and signs; every key
   configured stays in the ring and is published at
   `GET /.well-known/aether-receipt-keys`. Rotation is adding a key and
   moving `aether.receipts.active-key-id`. Retiring a key for good is
   removing it from configuration, which deliberately makes its receipts
   unverifiable.
4. **Built at the end of the response pipeline from what the response
   already says.** The chat controller attaches the receipt last, reading
   the cost and cache headers, the usage in the body and the request's route
   selection. It adds no provider call and leaves the controller's check
   order untouched. The counterfactual prices the same usage on the route
   the client asked for (the strong tier of a tiered route).
5. **Opt-in through configuration, not the database.** A gateway-wide switch
   and a per-key map in `aether.receipts.*`, like tool-result screening. No
   migration is needed.

## Consequences

- Other features add to `optimizations_applied` by calling
  `OptimizationsApplied.record(name)` on the request's ledger.
- Streamed responses and per-key savings totals in `GET /admin/costs` are
  follow-ups; the canonical form defined here is what they will sign.

## Update (issue #108, second increment)

- **One usage source for the counterfactual.** The non-tiered
  `cost_without_gateway_usd` now prices the full usage carried in the
  response body, prompt-cache write and read tokens included, the same
  usage `cost_usd` is priced from. It previously rebuilt usage from prompt
  and completion counts only, so a prompt-cache-heavy request was priced
  as if every input token were uncached. The provider's prompt cache is
  not a gateway saving, so both sides of the subtraction price it the same.
- **`/v1/responses` and `/v1/messages`.** Both delegate to the chat
  pipeline and copy its headers, so their non-streamed responses carry the
  same receipt with no extra code.
- **`aether receipt verify`.** The CLI re-canonicalises independently of
  the gateway's code (sorted keys, the same escaping, `signature` and
  `signing_key_id` dropped) and checks the Ed25519 signature against
  `/.well-known/aether-receipt-keys`. Re-canonicalising, rather than
  stripping the trailing fields, accepts the decoded JSON however a client
  re-formatted it.
- With receipts on and no keys configured, an ephemeral key is generated at
  startup; its receipts stop verifying after a restart. Production
  deployments must configure keys.
