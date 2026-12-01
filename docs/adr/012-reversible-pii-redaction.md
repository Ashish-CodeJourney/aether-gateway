---
title: "ADR-012: Reversible PII redaction at the provider boundary"
slug: docs/adr/reversible-pii-redaction
sidebar:
  order: 11
---

## Context

Every chat and embeddings request the gateway forwards leaves the
operator's trust boundary for a third-party provider. Prompts routinely
carry personal data (emails, phone numbers, card numbers, IBANs, SSNs,
IP addresses) and, by accident, credentials (cloud keys, API tokens,
private keys, JWTs). Operators need to keep that data from reaching the
provider without breaking the application that sent it: an assistant
asked to "draft a reply to jane@corp.io" must still say "jane@corp.io"
to the user.

The same requests also flow through the response cache, the request log
and the metrics pipeline, each of which could leak or persist the data
in its own way.

## Decision

1. **Detection is a pure domain component.** `PiiDetector` in
   `gateway-core` (`com.aether.gateway.core.domain.pii`) is a stateless
   function from text and a category set to non-overlapping
   `PiiMatch` spans. It has no framework dependency and is tested in
   isolation, including false-positive cases. Regexes find candidates;
   checksums confirm the ones that have them (Luhn for cards, ISO 13616
   mod-97 for IBANs), and structural validators reject look-alikes
   (IPv6 group counts, phone digit counts, SSN reserved ranges, octet
   ranges and version-number contexts for IPv4). Overlaps are resolved
   by a fixed category precedence (secret, email, IBAN, card, SSN, IP,
   phone), then by length.
2. **Placeholders are stable per request.** `PiiRedactor` replaces each
   distinct value with `[CATEGORY_n]`, numbered per category in order of
   first appearance across every message of the request, so the same
   value in two messages gets the same placeholder. Placeholder numbers
   the caller already wrote literally are skipped, so a literal
   `[EMAIL_1]` in a prompt can never be confused with a redacted value.
3. **The mapping lives only in request memory.** `PiiVault` (placeholder
   to original) is an immutable value held on the request's reactive
   pipeline. It is never logged, cached, persisted or put in a metric;
   its `toString` reports only the entry count.
4. **Four per-key modes** (`PiiPolicy`): `off` (default, no scanning),
   `redact` (placeholders upstream, originals restored in the response),
   `mask` (placeholders upstream, never restored) and `block` (HTTP 400
   `pii_detected`, naming categories, never values). A policy also
   carries the enabled category set. It is stored on the `api_key` row
   (`V8__api_key_pii_policy.sql`) or in the lite-mode key store, and set
   through `PUT /admin/api-keys/{id}/pii-policy`.
5. **Where it runs.** `gateway-proxy` screens the request after
   authentication and quota admission (the policy belongs to the key)
   and before the cache lookup and provider call. Everything downstream
   of that point, including the cache, sees only the redacted request.
   Blocking releases the quota reservation and logs the request with
   status `PII_BLOCKED`.
6. **Restoration.** Non-streaming responses and cache hits are restored
   on the DTO the client receives; tool-call arguments are restored with
   JSON-string escaping so a restored value cannot break the JSON.
   Streaming uses `StreamingRestorer`, an immutable state machine that
   holds back at most one trailing fragment that could still become a
   placeholder (a `[` followed only by `A-Z`, `0-9`, `_`, capped at 48
   characters) and releases it as soon as it completes or cannot.
7. **All message roles are scanned**, not only user/system/tool. Prior
   assistant turns echo restored originals back to the gateway on the
   next turn, so skipping them would send the original values upstream
   on every follow-up.
8. **Metrics count, never carry.** `aether_gateway_pii_detections_total`
   is tagged only with `category` and `action` (the mode).

## Consequences

- Providers in `redact`/`mask`/`block` mode never see enabled-category
  PII from the request. They can still see PII the detectors miss;
  pattern detection is not a DLP guarantee, and names and street
  addresses are out of scope by design (no NER model in the hot path).
- A provider sees placeholders instead of values, which can change
  answers that depend on the value itself ("is this card a Visa?").
  That is the cost of the guarantee; `off` stays the default.
- The cache stores placeholder-form responses keyed on placeholder-form
  requests. See [cache correctness](../design/cache-correctness.md#pii-redaction-and-the-cache).
- Streamed tool-call argument fragments are passed through unrestored;
  only streamed text content is restored.
- Scanning adds a regex pass per message on keys that opt in; keys left
  `off` skip it entirely.
