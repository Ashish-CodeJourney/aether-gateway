---
title: "ADR-031: Template-aware cache keys"
slug: docs/adr/template-aware-cache-keys
sidebar:
  order: 31
---

## Context

Issue #112: support bots and RAG pipelines send the same long system or
template prompt with a small variable part. Semantic matching over the
whole rendered prompt is dominated by the template, so two requests with
different variable values look almost identical to the embedding model,
and a template edit that keeps most of the text can still match answers
produced under the old wording.

## Decision

1. **The template travels on the domain request.** `ChatCompletionRequest`
   carries an optional `CacheTemplate`: `Registered(promptId, version,
   variables)` for a request that used `X-Aether-Prompt`, or
   `SystemPrompt` for a route with `cache.template: true`. The controller
   attaches it. Adapters ignore it, so no provider behaves differently.
2. **All key logic stays in `CacheKey`.** The exact hash, the text that
   semantic matching embeds (`semanticText`) and the extra fingerprint
   tokens (`templateToken`, `slotTokens`) are computed there. The Postgres,
   in-memory and SQLite caches all use them unchanged, so there is no
   schema change and no migration.
3. **Template identity goes into the exact key and the fingerprint.** A
   registered prompt keys on its immutable id and exact version, so a new
   version is always a miss. A system-prompt template keys on the hash of
   its normalised system text, so any edit is a miss. The identity is also
   added to the entity/numeric fingerprint, which must match exactly for a
   semantic hit, so a semantic hit never crosses templates or versions.
4. **Each variable's facts are bound to its slot.** One fingerprint token
   per variable holds the variable name and the fingerprint of its value.
   Swapping values between slots is therefore never a semantic hit, while
   a paraphrased value with the same facts still is.
5. **Redaction drops the template.** If PII screening found anything, the
   request falls back to its full-text key, so raw variable values are
   never hashed or stored as semantic text for a redacted request.

## Consequences

- No migration and no new setting beyond the per-route `cache.template`.
- Entries written before this change are unaffected. Templated requests
  use a different key shape, so they never match old entries. That costs
  a cold cache once and never returns a wrong answer.
- A registered prompt's extra, unused variables are part of the key. This
  can only cause misses.
