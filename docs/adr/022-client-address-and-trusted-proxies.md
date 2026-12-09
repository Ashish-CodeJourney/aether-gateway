---
title: "ADR-022: Client address from trusted proxies only, rightmost untrusted hop"
slug: docs/adr/client-address-and-trusted-proxies
sidebar:
  order: 22
---

## Context

Issue #116 adds per-key IP allowlists. An allowlist is only as good as the
address it is checked against. Until now the gateway used the connection's
own remote address and deliberately ignored `X-Forwarded-For` (F9.5), which
is right when clients connect directly but makes every request look like it
comes from the load balancer when the gateway runs behind one. Believing
`X-Forwarded-For` unconditionally would let any caller name whatever address
its allowlist expects.

## Decision

1. **Opt-in trusted proxies.** `aether.security.trusted-proxies` lists the
   addresses or CIDR blocks of the operator's own proxies. Empty (the
   default) keeps the old behaviour: the connection address is the client.
2. **Believe the header only from a trusted peer.** `X-Forwarded-For` is read
   only when the connection itself comes from a trusted proxy.
3. **Rightmost untrusted hop.** The header is walked from the right,
   skipping trusted proxies; the first hop that is not trusted is the client.
   Anything the caller wrote to the left of that is ignored, so a forged
   value cannot be smuggled through a proxy that appends rather than
   replaces. If every hop is trusted, the leftmost one is used.
4. **One resolver for every use.** The allowlist check and the anonymous
   per-IP limit use the same `ClientIpResolver`, so the two cannot disagree.
5. **Literal addresses only.** Allowlist and trusted-proxy entries are parsed
   with `InetAddress.ofLiteral`; a host name is rejected rather than resolved,
   so no DNS lookup ever happens on the request path. An address that cannot
   be parsed (such as `unknown`) never matches a non-empty allowlist.

Spring's `server.forward-headers-strategy` was not used: it trusts the
headers from any peer unless the servlet/Netty layer is configured
separately, and it would change `getRemoteAddress()` for every component,
including ones that never asked for it.

## Consequences

- Operators behind a proxy must set `AETHER_SECURITY_TRUSTED_PROXIES`, or
  every allowlisted key will be refused (the proxy's address is outside the
  list). The usage guide says so next to the allowlist docs.
- `Forwarded` (RFC 7239) is not read; only `X-Forwarded-For`. It can be added
  to the same resolver if a deployment needs it.
