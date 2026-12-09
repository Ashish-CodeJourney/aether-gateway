---
title: "ADR-023: Master-key sources, bring-your-own provider keys, credential caching and log scrubbing"
slug: docs/adr/provider-credential-sources-byok-and-scrubbing
sidebar:
  order: 23
---

## Context

ADR-020 stored provider credentials encrypted under a master key read from
an environment variable, and read the credential from the database on
every upstream call. Issue #115 also asked for a KMS-style master-key
source, a per-key "bring your own provider key" mapping, scrubbing of
key-shaped strings from logs, and `credentialsRef` in the Spring Boot
starter. Reading the database on every call also made the store part of
every request's latency.

## Decision

1. **Master key behind a port.** `MasterKeySource` (gateway-core) returns
   the Base64 of the current master key. Three implementations, chosen by
   `aether.credentials.master-key-source`:
   - `env` (default): `aether.credentials.master-key`, as before.
   - `file`: a file path, for mounted Kubernetes/Docker secrets or a file a
     Vault agent renders, so the key never sits in the process environment.
   - `aws-kms`: envelope encryption. Config holds only the KMS-wrapped key
     (`CiphertextBlob`); one SigV4-signed `TrentService.Decrypt` call at
     startup unwraps it with the standard AWS credential chain. It reuses
     the project's own SigV4 signer and credential chain rather than adding
     the AWS SDK. Errors report the HTTP status and AWS error type only.
   Retired keys stay `id:base64` settings: they are needed only during a
   rotation window. Other KMSs (GCP KMS, Azure Key Vault, HashiCorp Vault
   transit) can be added behind the same port.
2. **Bring your own provider key.** A per-key table maps a `routing.yaml`
   provider name to a stored credential name (Postgres V23, SQLite schema
   20). The calling key's id now travels with the request
   (`RequestAttribution.apiKeyId`, `EmbeddingRequest.apiKeyId`), and every
   API-key provider is wrapped in `BringYourOwnKeyProviderAdapter`, which
   uses the mapped credential when one exists. A mapping to a credential
   that no longer exists fails the attempt (and fails over), never falls
   back silently to the gateway's own key, so a team is not billed to the
   operator by accident. Batch upload, creation, polling and result download
   use the same mapping, and a missing mapped credential refuses the batch. Cloud-credential providers
   (Bedrock, Vertex) are not wrapped.
3. **Short-TTL in-memory cache.** `ProviderCredentialVault.reveal` and the
   mapping lookup are cached per name/key for `aether.credentials.cache-ttl`
   (30 s). A rotate, delete, re-encrypt or mapping change through this
   instance drops the entry at once, so "rotation applies on the next
   request" holds on that instance; other replicas converge within the TTL.
   `PT0S` restores a read per call. The plaintext was already held in
   memory inside the built adapter, so the cache does not widen exposure.
4. **Log scrubbing at the encoder.** The gateway ships `logback-spring.xml`
   with Spring Boot's console pattern, replacing the `%m` and `%wEx`
   converters with ones that run `SecretScrubber` over the message and the
   stack trace. Scrubbing at the encoder covers every logger, including
   third-party libraries, without touching call sites.
5. **Starter.** The starter auto-configures an in-memory
   `ProviderCredentialStorePort` and a `ProviderCredentialVault` (both
   `@ConditionalOnMissingBean`) and resolves `credentialsRef` providers
   through it. It has no admin HTTP API or BYOK mapping, which belong to
   the gateway's HTTP layer.

## Consequences

- A multi-replica deployment sees a rotation on other replicas up to one
  TTL late. Operators who need instant global effect set `PT0S`.
- Pattern-based scrubbing is a safety net with false negatives (a key of
  an unknown shape) and rare false positives (a long `sk-` token that is
  not a key). Nothing in the gateway logs a key on purpose.
- Replacing the gateway's logging configuration (for example with
  structured JSON logging) drops the scrubbing converters unless the
  replacement keeps them.
- The AWS KMS source was verified against a signed-request stub, not a
  live KMS account.
