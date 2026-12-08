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

The signer now lives in `gateway-core` (`com.aether.gateway.core.sigv4`)
so the S3 audit exporter can reuse it; see ADR-013.

Credentials are referenced by environment variable name in
`routing.yaml`, never inline (F9.2), and base URLs still pass the
F9.3 SSRF check.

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

## Addendum (issue #14): default credential chains, still without the SDKs

The last consequence above said to adopt the SDKs' credential providers
if the default chains were needed. On review the chains are, like
signing, small and specified: a handful of HTTP calls with JSON or XML
responses. Adding `software.amazon.awssdk:auth` and
`google-auth-library` for them would bring back the HTTP stacks and
transitive dependencies this ADR rejected. So the chains are hand-rolled
too, opt-in per provider with `credentials: default` (`static` stays the
default):

- **AWS** (`AwsDefaultCredentialChain`): environment keys, static keys
  from the shared credentials/config profile, web identity
  (`AssumeRoleWithWebIdentity`, unsigned), the ECS/EKS container
  endpoint, then IMDSv2. The first source that yields credentials wins.
- **Google** (`GoogleApplicationDefaultCredentials`): the
  `GOOGLE_APPLICATION_CREDENTIALS` file (service account, authorized
  user, or external account with a file/URL subject token and optional
  service-account impersonation), gcloud's ADC file, then the metadata
  server.
- **Refresh**: a shared `RefreshingCache` serves the cached value,
  refreshes it on a virtual thread from 5 minutes before expiry, and
  refreshes in-line within the last minute. A failed background refresh
  keeps the current value.
- **SSRF**: the metadata endpoints are link-local (and, for AWS IPv6,
  unique-local). They are reached only through the credential sources
  with fixed addresses; provider base URLs pointing at them are still
  rejected. The F9.3 check now also rejects IPv6 unique-local addresses
  (fc00::/7), which it did not before. Every Google token URL read from a
  credentials file must pass the trusted-host policy.

Still not supported: AWS SSO, assume-role chains (`role_arn` +
`source_profile`), `credential_process`, and Google external accounts
sourced from AWS metadata or an executable. If those become
requirements, revisit this addendum.
