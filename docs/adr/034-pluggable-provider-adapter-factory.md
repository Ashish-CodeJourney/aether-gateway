---
title: "ADR-034: Pluggable provider adapter factory"
slug: docs/adr/pluggable-provider-adapter-factory
sidebar:
  order: 34
---

## Context

Issue #170. The code that maps a routing.yaml provider `type` to a
`ProviderAdapter` existed twice: in the starter's `ProviderAdapters` and
in the proxy's `GatewayConfig`. Azure OpenAI had to be added to both.
Neither copy could be extended, so an application could not add a
provider type and the planned TestKit could not register its in-process
mock. The proxy's copy read `System.getenv()` and `user.home` directly,
so nothing about it could be tested without the real environment.

Two constraints shaped the design:

- `gateway-providers` may depend only on `gateway-core`. ArchUnit fails
  the build if it imports `gateway-router`, where `ProviderConfig` lives.
- The starter exposes only `gateway-core` to the application
  (`api` dependency). An extension point elsewhere would force
  applications to depend on an internal module.

## Decision

1. **The port is in `gateway-core`.**
   `ProviderAdapterFactory.create(ProviderDefinition, ProviderAdapterContext)`
   returns an adapter, or an empty result to decline. The roadmap sketched
   the interface in `gateway-router`; it moved to the core because of the
   two constraints above.
2. **`ProviderDefinition` is an interface, and the routing records
   implement it.** `ProviderConfig`, `CloudSettings` and `AzureSettings`
   stay where they are, with the same components and constructors, so no
   existing API moves. `gateway-providers` reads a provider through the
   interface and never sees the router's types.
3. **`ProviderAdapterContext` is the seam for everything outside
   routing.yaml**: the environment map, the home directory, the clock, the
   check a token endpoint must pass, and the API key already resolved for
   the provider. The default is the real process environment. A
   `ProviderAdapterContext` bean replaces it in the starter and the proxy.
   Its `toString` prints neither the environment nor the key.
4. **One built-in factory.** `BuiltInProviderAdapters` in
   `gateway-providers` holds the only type switch. It declines any type
   outside `BuiltInProviderTypes`.
5. **One resolver.** `ProviderAdapterResolver` in `gateway-router` does
   what both wirings did around their switch: it reads the key from the
   variable named by `apiKeyEnvVar`, wraps a `credentialsRef` provider in
   `StoredCredentialProviderAdapter`, then asks the factories. Bring-your-
   own-key stays in the proxy, around the resolver, because only the proxy
   has API keys to map.
6. **Custom factories first, in order, then the built-in one.** Both the
   starter and the proxy collect `ProviderAdapterFactory` beans with
   `ObjectProvider.orderedStream()`. A custom factory can therefore replace
   a built-in type, which is what a test slice needs to swap real providers
   for fakes. The built-in factory is not a bean, so it is always last.
7. **An unknown type is refused at load.** Before this change a type
   nothing recognised was silently built as the mock adapter (or, with no
   `baseUrl`, died on a `NullPointerException` in the base URL check). A
   typo such as `antropic` therefore loaded and failed every request. Now
   a type that no custom factory and no built-in claims stops the load or
   reload, with or without a `baseUrl`, and the message names the provider,
   lists the built-in types and says a custom type needs a
   `ProviderAdapterFactory` bean. `POST /admin/routes/reload` reports it as
   a `400` carrying that message, like a rejected base URL, not a `500`.
   `mock` and `echo` stay explicit types,
   and a provider with no `type` is still `mock`. This is a deliberate
   behaviour change, decided in review of the pull request, and belongs in
   the release notes.
8. **A custom provider with no `baseUrl` is not address-checked.** It
   answers in-process and has no address. A custom provider that does name
   a `baseUrl` goes through the same validator as a built-in one: the
   operator's allow-list of provider hosts (issue #166) applies to it, and
   so does the hard refusal of link-local and metadata addresses.
9. **The allow-list stops at base URLs.** The context's endpoint check,
   which Azure and Vertex token endpoints go through, is the strict
   validator with no allow-list. `ProviderAdapterResolver.systemContext()`
   builds it, and neither wiring passes the operator's allow-list to it, so
   allow-listing a host for a self-hosted model never lets the gateway
   fetch credentials from that host.
10. **A reload builds every adapter before it commits anything.**
   `RoutingPolicyRepository` used to publish the new routes and then build
   adapters, so a provider that could not be built left new routes pointing
   at old adapters. Unknown types now fail in that step, so the order had
   to change for a rejected reload to leave the previous policy serving.

## Differences between the two old copies

| Difference | Resolution |
| --- | --- |
| The starter treated a key variable that is set but blank as unset. The proxy passed the blank value to the adapter. Only Gemini's chat calls can tell: they send an empty `key` query parameter. | Kept. The resolver treats blank as unset; the proxy opts into its old behaviour with `passingBlankApiKeysThrough()`. Making the proxy match the starter is a behaviour change for a separate decision. |
| The proxy wraps API-key providers in `BringYourOwnKeyProviderAdapter`; the starter has no key mappings. | Kept. The wrapper stays in the proxy and rebuilds through `resolver.withApiKey(...)`. |
| The starter took the environment and home directory as constructor arguments; the proxy read them from `System` at each use. | Unified on `ProviderAdapterContext`. The default reads the same real values. |
| The starter read stored credentials through a function argument; the proxy called the vault directly. | Unified: both pass `vault::reveal` to the resolver. |
| The proxy looked variables up with `System.getenv(name)`, which ignores case on Windows; the starter looked them up in the `System.getenv()` map, which does not. | Unified on the map. This only differs for a gateway run directly on Windows with a variable name in the wrong case. |

## Consequences

- A new provider type is added in one place, and the starter and the
  gateway cannot disagree about what a type means.
- `gateway-core` gains one port and three supporting types. No module
  gains a dependency on another module.
- A custom factory receives only the standard provider settings. Extra
  keys under a provider in routing.yaml are still dropped by the parser;
  passing them through needs a parser change and is left for when a
  custom type needs it.
- `credentialsRef` and bring-your-own-key remain limited to the built-in
  API-key types.
- The built-in adapters still create their own HTTP client builders. The
  context does not carry them because `gateway-core` cannot name Spring
  types; injecting them would be a constructor argument of
  `BuiltInProviderAdapters` when something needs it.
- The gateway finds factory beans, but the published image has no way to
  load a plug-in jar. Custom types in the gateway need a custom build.
- A routing file that named an unrecognised type and loaded before no
  longer loads. No shipped example, manifest or test fixture did; an
  operator who relied on the fallback sets `type: mock`.
