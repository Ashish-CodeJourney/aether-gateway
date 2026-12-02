---
title: "ADR-011: Bedrock and Vertex auth is implemented in-house, not via the AWS or Google SDKs"
slug: docs/adr/hand-rolled-cloud-auth-for-bedrock-and-vertex
sidebar:
  order: 11
---

## Context

Cross-cloud Claude failover (`anthropic` → `bedrock` → `vertex`) needs
two new provider adapters. The model API on both clouds is Anthropic's
own Messages API body and event vocabulary, so the existing Anthropic
translation is reused as-is. What differs is transport and auth:

- **Bedrock** needs AWS Signature Version 4 on every request, and its
  streaming endpoint (`InvokeModelWithResponseStream`) returns the
  binary `application/vnd.amazon.eventstream` framing rather than SSE.
- **Vertex AI** needs an OAuth 2.0 access token minted from a service
  account key (a self-signed RS256 JWT exchanged at the token
  endpoint), cached until shortly before it expires.

The obvious option is the official SDKs (`software.amazon.awssdk:bedrockruntime`
with its signer and event-stream decoder; `com.google.auth:google-auth-library-oauth2-http`).
They are well tested, but:

- the AWS SDK v2 pulls in its own HTTP client stack (Netty or Apache),
  its own retry/backoff policy and its own async runtime. The gateway
  already owns retries, breakers and bulkheads (ADR-003) and already
  streams through Spring WebClient (ADR-002); a second retry layer under
  ours would distort failover timing and breaker statistics;
- the Google auth library brings Guava, Google HTTP client and gson for
  what is ~60 lines of JDK crypto plus one form POST;
- neither SDK lets the existing MockWebServer contract tests run the
  real wire path end to end without extra endpoint-override plumbing.

The pieces actually required are small, specified and testable against
published vectors: SigV4 (canonical request, string-to-sign, HMAC key
derivation), the event-stream frame format (length-prefixed, CRC32
checked), and JWT-bearer token exchange (RFC 7523).

## Decision

Implement these in `gateway-providers` with the JDK only:

- `SigV4Signer` - pure functions, verified against AWS's published
  Signature Version 4 test-suite vectors (`get-vanilla`, `post-vanilla`,
  `get-vanilla-query-order-key-case`) and the documented signing-key
  derivation example. Non-S3 canonical URIs are encoded twice, which
  matters for Bedrock model IDs containing `:`.
- `EventStreamDecoder` - pure frame decoder that validates both prelude
  and message CRCs and carries partial frames across network reads.
- `ServiceAccountTokenSource` - mints and caches Vertex access tokens
  from a service-account JSON, refreshing 60 seconds before expiry.

Credentials are referenced by environment variable name in
`routing.yaml`, never inline (F9.2), and base URLs still pass the
F9.3 SSRF check. A Vertex service-account key's `token_uri` is checked
the same way when the key is loaded: `https` only, host allow-listed
(default `oauth2.googleapis.com`; override with
`AETHER_PROVIDERS_VERTEX_ALLOWED_TOKEN_HOSTS`), and no private or
reserved resolved address.

## Consequences

- No new runtime dependencies; HTTP, retries and streaming stay on the
  stack every other adapter already uses.
- The gateway owns correctness of signing and token minting. That is
  mitigated by test vectors and mutation-checked tests, but it is not
  verified against live AWS or Google endpoints (the same caveat the
  Anthropic adapter carries).
- Not supported: the AWS default credential chain (instance profiles,
  SSO, `~/.aws` files, web identity) and Google Application Default
  Credentials beyond a service-account key. Long-lived or STS session
  credentials supplied through env vars are supported. If those
  credential sources become a requirement, revisit this decision and
  adopt the SDKs' credential providers only, still signing ourselves.
