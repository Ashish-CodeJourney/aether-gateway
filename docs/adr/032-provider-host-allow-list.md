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
