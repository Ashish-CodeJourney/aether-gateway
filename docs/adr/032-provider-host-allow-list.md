---
title: "ADR-032: Operator allow-list for provider hosts on private addresses"
slug: docs/adr/provider-host-allow-list
sidebar:
  order: 32
---

## Context

F9.3 rejects a provider base URL that resolves to a loopback, RFC 1918,
link-local or unique-local address, at startup and on every reload
(`ProviderBaseUrlValidator`). Only the `mock` and `echo` types were exempt.
That is the right default, but it had no exception, so the usual ways to run
a self-hosted model were all refused (issue #166): Ollama on `localhost` or
`host.docker.internal`, vLLM behind a Compose or Kubernetes service name.
The `ollama` provider type was advertised and could not be used as most
people deploy it. MCP servers already have an operator allow-list
(`aether.mcp.allowed-internal-hosts`, ADR-014).

### Threat model

The check exists because the routing file and the process configuration are
not always written by the same hands. `routing.yaml` is the file that
changes: it is reloaded at runtime, edited through GitOps pull requests and
config maps, and sometimes generated. Whoever can change it can aim the
gateway, and any provider API key it attaches, at an address inside the
operator's network: a cloud metadata endpoint, an internal admin service.
The environment the process starts with is set once, by whoever deploys the
gateway, and cannot be changed by a reload.

So an exception has to come from the deployment configuration, never from
the routing file, and it has to name what is allowed rather than switch the
check off.

## Decision

1. **A deny-by-default allow-list.** `aether.security.allowed-provider-hosts`
   (`AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS`) is a comma-separated list of
   host names, IP addresses and CIDR ranges. Empty, the default, leaves the
   check exactly as it was. There is no "allow all private addresses"
   switch: an operator who wants that has to write the ranges down.
2. **Read once, from process configuration.** `RoutingPolicyRepository` is
   given the list when it is constructed and keeps it for the life of the
   process. A reload re-reads `routing.yaml` and validates it against the
   same list; nothing in the routing file can widen it.
3. **A host name entry trusts the name.** A base URL whose host equals a
   listed name (case-insensitive, exact, no wildcards) is accepted whatever
   private address it resolves to, and also when it does not resolve yet.
   This is what makes `ollama`, `host.docker.internal` and
   `vllm.models.svc.cluster.local` work: their addresses are assigned by
   Docker or the cluster and are not known when the list is written, and
   the gateway often starts before the model container exists. The cost is
   that the entry vouches for whatever that name resolves to, now and
   later; whoever controls its DNS answer controls where requests go,
   within the limit of decision 5.
4. **An address or range entry trusts addresses, not names.** A base URL not
   matched by name is resolved, and every address it resolves to must be
   either public or inside a listed address or range. One private address
   outside the list rejects the provider, as before, so a record that mixes
   an allowed address with another internal one is still refused.
5. **Link-local and metadata addresses are never opened.** An address in
   `169.254.0.0/16` or `fe80::/10`, or one of the AWS IPv6 metadata
   addresses (`fd00:ec2::254`, `fd00:ec2::23`), is refused before the list
   is consulted. A listed address or range does not open it, so `0.0.0.0/0`
   and `169.254.0.0/16` cannot reach the instance metadata service. A
   trusted host name is resolved best-effort when the routing policy loads;
   if it resolves and any address is in this set, the provider is rejected
   with a message saying these addresses cannot be allow-listed. Every
   cloud keeps its credential service on a link-local address and no model
   server belongs there, so this is the one place the gateway overrides an
   explicit entry.
6. **Provider base URLs only.** The Azure and Vertex token endpoints, MCP
   server URLs and budget-alert webhooks keep their own checks and are not
   affected: the no-argument `ProviderBaseUrlValidator` they use has no
   allow-list. MCP keeps its separate setting, so allowing a model host does
   not also allow tool servers on it.
7. **Fail fast on a malformed list.** An entry that is not a host name,
   address or range (a URL, a `host:port`, a wildcard, `10/8`) stops the
   gateway at startup with a message naming the entry and the setting,
   rather than being ignored and leaving the operator with a provider that
   is rejected for no visible reason.
8. **The rejection names the setting.** A refused provider base URL now ends
   with the property and variable that would allow it, in the startup error
   and in the reload's `400` body.

The proxy reads the property with `@Value`; the Spring Boot starter binds
`aether.security.allowed-provider-hosts` on `AetherProperties`. CIDR
matching reuses `IpAllowlist` from `gateway-core` (ADR-022).

### Alternatives considered

- **A boolean that disables the check.** Simplest, and it removes the
  protection for every provider at once, including against the metadata
  endpoints. Rejected.
- **Exempting the `ollama` type**, like `mock` and `echo`. The type says
  what wire format to speak, not where the server may be; a routing change
  could then reach any internal address by declaring it `ollama`. Rejected.
- **Putting the list in `routing.yaml`.** The file would then authorize
  itself, which is the thing the check is there to prevent. Rejected.
- **Reusing `aether.mcp.allowed-internal-hosts`.** One list for model hosts
  and tool servers would widen each whenever the other needed an entry.
  Rejected.

## Consequences

- Local Ollama, vLLM and other self-hosted servers work once their host is
  listed; nothing changes for a deployment that sets nothing.
- A host name entry is only as trustworthy as the DNS that answers for it.
  The docs recommend names served by the operator's own Docker network or
  cluster DNS, and a range when the operator wants a guarantee about the
  addresses.
- As before this change, addresses are checked when the routing policy
  loads, not on each request. A public name that later starts resolving to a
  private address is not re-checked until the next reload or restart. A
  connect-time check in the HTTP clients would close that and is not part
  of this decision.
- Changing the list needs a restart. That is deliberate (decision 2).
- A model server on a link-local address cannot be used as a provider at
  all. None of the supported ways of running one puts it there.
- The metadata check on a trusted name runs when the policy loads, like
  every other check here. A trusted name that starts resolving to a
  metadata address after that is not caught until the next reload or
  restart; the connect-time check noted above would close that too.

## Addendum, 2026-12-27: a host that does not resolve at startup (issue #199)

### What changed

Decisions 1 to 8 stand. What moved is *when* the check runs, and what a
lookup failure means.

Until now every provider host was resolved while the routing policy loaded,
and a lookup failure was treated like a forbidden address. A gateway, or an
application on the starter, therefore could not start or restart while DNS
was down or while one vendor's name did not resolve, even with healthy
providers further down the chain. A lookup failure is not evidence of a
private address, so:

1. **The first load does not depend on DNS.** When the process starts, a
   provider whose host does not resolve is kept. One `WARN` names the
   provider and the host, and the provider is marked *unverified*.
2. **Nothing is sent to an unverified host.** Every provider with an address
   is reached through a guard that runs the same check as at load (same
   allow-list, same hard deny of link-local and metadata addresses, every
   resolved address must pass). Until the check has passed, a call answers
   `502 provider_unreachable` without leaving the process, and the router
   retries and fails over as for any unreachable provider. An unverified host
   is looked up again at most every 5 seconds.
3. **The check is repeated while the policy is in force.** A verified host is
   resolved and checked again at most every 30 seconds, before a call or when
   provider status is read. If its addresses no longer pass, the provider is
   *refused*: not called, with one `WARN` per change, until they pass again.
   This closes the gap the Consequences section above records ("a public name
   that later starts resolving to a private address is not re-checked until
   the next reload or restart"), to the extent described under *Residual
   risk* below.
4. **A forbidden address still fails the load.** A literal private address,
   or a host that does resolve to one, stops startup and rejects a reload
   exactly as before.
5. **An explicit reload stays strict.** `POST /admin/routes/reload` (and
   `RoutingPolicyRepository.reload()` called from application code) rejects a
   host that does not resolve, with `400` and the previous policy kept. A
   reload is a deliberate act with someone watching the answer, which is the
   moment to catch a mistyped host; a restart is often not deliberate at all.
6. **Token endpoints follow the same rule by a different route.** The Azure
   and Vertex adapters check their token endpoint while they are built
   (decision 6: strictly, no allow-list). If that host does not resolve on
   the first load, the provider is built later instead: building is tried
   again before calls, at most every 5 seconds, and runs the same checks, so a
   token endpoint on a forbidden address is still refused. Until it is built
   the provider answers `502 provider_unreachable`.
7. **A lookup that fails after a host was verified changes nothing.** It says
   nothing new about the addresses, so the provider stays callable and the
   HTTP client's own lookup decides whether the call can be made. Turning a
   DNS outage into a refusal would make the gateway less available than its
   clients' DNS caches already allow.
8. **A trusted host name** (decision 3) is still accepted when it does not
   resolve, at startup and afterwards. When it resolves, its addresses are
   now re-checked against decision 5's hard deny every 30 seconds, not only
   at load.

`GET /admin/providers/health` reports `address` as `ok`, `unverified` or
`refused` with the reason, and the gauge
`aether_gateway_provider_address_unverified{provider}` is `1` for the last
two. The intervals are constants (`ProviderAddressGuard`), not settings.

### DNS rebinding: what this does and does not close

The requirement for this change was that it must not open a rebinding hole
wider than the one that existed.

*Before.* Addresses were checked once, when the policy loaded. Every
connection after that used whatever the HTTP client's resolver returned at
that moment, unchecked. A name that passed at load and was later pointed at
an internal address was followed until the next reload or restart, with the
provider's API key attached.

*Now.* The same lookups happen, plus the guard's. For the guard to let a call
through, its own most recent lookup, at most 30 seconds old, must have
returned only acceptable addresses. No call is made on the strength of a
check that was never run: a host that has not resolved is not called at all.
Compared with before, the window in which a changed answer goes unnoticed
shrinks from "until the next reload" to at most 30 seconds, and a host that
could not be checked at startup is covered by the same guard, so the lenient
start adds no new unchecked path.

### Residual risk

The guard and the HTTP client still resolve separately, so the addresses a
connection uses are not guaranteed to be the ones the guard verified:

- **Clients on the JDK resolver** (the JDK `HttpClient`, Apache HttpClient 5
  and Jetty, one of which an application on the starter gets depending on
  its classpath) share `InetAddress`'s cache with the guard. While an entry is cached (30 seconds by default for a
  successful lookup, and longer when `networkaddress.cache.ttl` says so) both
  see the same addresses. The cache ignores the record's TTL, so an attacker
  who controls the name's DNS gets at most one chance per cache lifetime to
  have the entry expire between the guard's lookup and the client's and
  answer the two differently.
- **Reactor Netty**, which the gateway itself uses for provider calls, has
  its own asynchronous resolver and cache that honours record TTLs. The
  guard's lookup and the connection's lookup are independent. An attacker who
  controls the authoritative DNS for a provider's host can answer the guard
  with a public address and the connection with an internal one (TTL 0, or
  answers chosen per query). The guard does not prevent this. It is the same
  exposure as before this change, not a new one: before, the same attacker
  only had to change the record once after load.
- **Redirects.** The adapters do not set a redirect policy, so the client
  library's default applies. Reactor Netty and the JDK `HttpClient`, the two
  the gateway itself can end up on, do not follow redirects. Apache
  HttpClient 5 and Jetty, which an application on the starter may have, do,
  and the address a redirect leads to is not checked. That was already so
  before this change and is part of what an owned client factory would fix.

Who can mount it: someone who both controls the DNS answer for a provider
host and can get that host into `routing.yaml`, or who takes over the DNS of
a host already there. The allow-list threat model above (the routing file is
less trusted than the process configuration) makes the first combination the
one that matters. Link-local and metadata addresses are no better protected
against this than other internal addresses, since the hard deny is enforced
by the same guard.

### Why connections are not pinned to the verified addresses

Pinning (handing the HTTP client the addresses the guard verified, so there
is one lookup and no gap) is the complete fix and was considered for this
change. It was left out because the adapters do not share one HTTP client:
each builds its own `RestClient` and `WebClient` from Spring's default
builders, and the underlying client is Reactor Netty in the gateway and any
of four libraries in an application on the starter, each with a different
resolver hook (a Netty `AddressResolverGroup`, an HttpClient 5 `DnsResolver`,
a Jetty `SocketAddressResolver`; the JDK client has none per client). Doing it
means first giving every adapter one client factory the gateway owns, which
is the same seam upstream timeouts (issue #193) introduce. Pinning belongs on
top of that factory as its own change. Until then the residual risk above is
accepted and documented here and in the providers guide.

### Consequences of the addendum

- A gateway or application starts without DNS, and with any one provider's
  name not resolving. Its other providers serve.
- A mistyped host is no longer caught by a failed start. It is caught by the
  startup `WARN`, by provider health, by the gauge, and by a reload. This is
  the cost of the change; the production checklist says to alert on the
  gauge.
- The first call after each 30 second interval pays for one name lookup per
  provider, on the calling thread. With the JDK's cache this is usually a
  cache hit. Only that one call waits: calls that arrive while the lookup is
  in progress go by the last verdict, so a slow resolver does not queue the
  traffic of a verified provider, and never lets a call through to a host
  that has not been verified.
- A test that loads a real-provider routing file no longer needs network
  access.

