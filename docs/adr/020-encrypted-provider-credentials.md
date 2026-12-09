---
title: "ADR-020: AES-256-GCM provider credentials with a configured master key"
slug: docs/adr/encrypted-provider-credentials
sidebar:
  order: 20
---

## Context

Issue #115: provider API keys come only from environment variables named in
`routing.yaml`, so adding or rotating one needs a redeploy. Operators want to
manage them through the admin API, without a database dump ever exposing a
key, in both full (Postgres) and lite (SQLite) mode.

## Decision

1. **AES-256-GCM from the JDK, in `gateway-core`.** No new dependency, and
   `gateway-core` keeps its "JDK only" rule. Every write draws a fresh random
   96-bit nonce from `SecureRandom`; the 128-bit tag travels inside the
   ciphertext. The credential name is the associated data, so a ciphertext
   copied onto another row fails authentication instead of handing one
   provider another's key.
2. **Each row stores `key_id`, `nonce` and `ciphertext` (Base64 text).** No
   column can hold plaintext. Base64 text keeps the Postgres (V19) and
   SQLite (LiteSchema 16) tables identical and portable.
3. **The master key is configuration** (`AETHER_CREDENTIALS_MASTER_KEY`, with
   `AETHER_CREDENTIALS_MASTER_KEY_ID`). Retired keys
   (`AETHER_CREDENTIALS_RETIRED_MASTER_KEYS`) only decrypt; an admin call
   re-encrypts every row whose `key_id` is not current, in place. Without a
   master key the feature is off: the admin API answers 503 and env-var
   credentials work exactly as before.
4. **Keys are read on every call, adapters are rebuilt only on change.** A
   provider with `credentialsRef` is wrapped in an adapter that asks the vault
   for the key per call and rebuilds the real adapter when the key's SHA-256
   digest changes. Rotation applies to the next request with no restart and
   no change to any provider adapter, so every API-key provider behaves the
   same. The cost is one primary-key read per call.
5. **The secret never leaves through the API.** Create and rotate accept it;
   every response is a DTO with no field that could hold it, and request
   records override `toString` so the secret is not printed by accident.

## Consequences

- Losing the master key makes stored credentials unrecoverable; operators
  must back it up like any other root secret.
- Cloud providers (Bedrock, Vertex) keep their own credential chains and
  refuse `credentialsRef`.
- Deferred: KMS-backed master keys, per-API-key "bring your own provider
  key" mapping, a cache in front of the per-call vault read, and log
  scrubbing of key-shaped strings.
