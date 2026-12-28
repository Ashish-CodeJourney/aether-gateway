---
title: "ADR-043: One set of resilience settings for the gateway and the starter"
slug: docs/adr/shared-resilience-settings
sidebar:
  order: 43
---

## Status

Accepted (2026-12-28). Extends [ADR-038](038-upstream-timeouts.md), which
did the same for timeouts.

## Context

Issue #201. The number of retries, the waits between them, the circuit
breaker's thresholds and the bulkhead's size were constants, written once in
the gateway's configuration class and once in the starter's. They were
documented in neither. An application whose calls take minutes could not size
its bulkhead, and a Spring test had to rebuild its context to get a closed
circuit breaker. The two sets of constants were equal, but nothing kept them
so.

## Decision

1. **The settings are properties in the gateway and in the starter**, next to
   `aether.routing.timeouts.*`: `aether.routing.retries.*`,
   `aether.routing.circuit-breaker.*` and `aether.routing.bulkhead.*`.
   `aether.routing.retry-after.max-wait` (#188) is one of them.

2. **One class owns them.** `ResilienceSetting` in `aether-gateway-router`
   has each property's name, default and range, and `ResilienceSettings`
   reads the values and builds the registries. Both sides call it. The names
   are Aether's own and not Resilience4j's, so the library can change without
   changing anyone's configuration.

3. **Drift fails the build.** The two places that have to repeat a name or a
   default are the starter's properties class, which Spring binds, and the
   gateway's `application.yml`, which maps environment variables. A test
   compares both with the shared class, for these settings and the timeouts.

4. **The grammar is that of the timeouts.** Durations need a unit, a value out
   of range stops the start, and the message names the property. Two pairs are
   checked against each other: a minimum of calls larger than the window, which
   Resilience4j would lower silently, and a first wait longer than the longest.

5. **No defaults change**, and there are no overrides per route or provider.
   The gateway had none, and a breaker or a bulkhead belongs to a provider
   shared by every route, so a value per route would have no clear meaning.

## Consequences

- Values take effect at startup; reloading `routing.yaml` does not change
  them.
- An application that defines its own registry bean keeps full control, and
  the properties do not apply to that registry.
- The TestKit's gateway keeps its own settings, chosen for tests.
