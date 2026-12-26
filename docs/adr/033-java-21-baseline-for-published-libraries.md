---
title: "ADR-033: Java 21 baseline for the published libraries"
slug: docs/adr/java-21-baseline-for-published-libraries
sidebar:
  order: 33
---

## Context

Issue #169: the whole build targeted Java 25, so the Spring Boot starter
and the modules published with it to Maven Central could only be loaded
by applications already running on Java 25. Most Spring Boot applications
run on Java 17 or 21, and Spring Boot 4.1 itself only needs 17. The
starter is a library that runs inside someone else's application, so its
Java version is that application's decision, not ours. The gateway server
is different: we ship it as jars and Docker images with their own runtime,
so it can use whatever Java we choose.

An audit of the published modules compiled with `--release 21` found one
use of a newer API, `InetAddress.ofLiteral` (Java 22) in `IpAllowlist`,
and no newer language feature or preview feature. Every third-party jar
on their runtime classpaths is Java 17 bytecode or older, apart from
multi-release classes under `META-INF/versions`.

## Decision

1. **Two baselines.** Modules published to Maven Central target Java 21.
   Today that is `aether-spring-boot-starter`, `gateway-core`,
   `gateway-router`, `gateway-providers`, `gateway-cache`, `gateway-quota`,
   `gateway-observability` and `gateway-sqlite`. Everything else
   (`gateway-proxy`, `gateway-admin`, `gateway-registry`, `gateway-cli`,
   `mock-provider`, `gateway-bench`, the acceptance tests) stays on Java 25.
2. **One list decides.** The baseline is applied to every entry of
   `publishedModules` in `aether-gateway/build.gradle.kts`, the same map
   that configures publishing. A module added there compiles for Java 21
   with no other change.
3. **Same toolchain, lower release.** Published modules still compile with
   the Java 25 toolchain, with `options.release = 21`. `--release` checks
   both the language level and the JDK API against Java 21, so a newer API
   is a compile error, and Gradle records JVM 21 in the published module
   metadata. Gradle also refuses a published module that depends on a
   Java 25 module, since no compatible variant exists.
4. **The jars are checked, not assumed.** `verifyJava21Bytecode` opens each
   published module's jar and fails unless every class file is major
   version 65. It also fails when a runtime dependency ships a class newer
   than that outside `META-INF/versions`, because such a dependency breaks
   a Java 21 application just the same. It is part of `check`, runs in CI,
   and every publish task depends on it.
5. **The starter is run on Java 21.** `testJava21` runs the starter's unit
   tests, including the sample application that starts a Spring context
   and fails over between two providers, on a Java 21 toolchain. Its tests
   are compiled for Java 21 as well so they can load there. Other published
   modules keep their tests on Java 25: `gateway-core`'s ArchUnit suite
   depends on the Java 25 server modules, and the starter's tests already
   load every published module. A module joins the Java 21 run by being
   added to `modulesTestedOnLibraryJava`.
6. **Newer APIs are replaced, not shimmed.** `IpAllowlist` now calls
   `InetAddress.getByName`, but only for a text that cannot be a host
   name: a complete IPv4 literal, or a text with a colon that starts the
   way an IPv6 literal does. That keeps the rule that a host name is never
   resolved. No multi-release jar and no reflection.
7. **Toolchains are provisioned.** The foojay resolver is applied in
   `settings.gradle.kts`, so Gradle downloads Java 21 (or 25) when a
   machine does not have it. CI installs both with `setup-java`.

## Consequences

- Applications on Java 21 or newer can use the starter. Java 17 is not
  supported: the code uses pattern matching for `switch`, sequenced
  collections and virtual threads, all of which arrived in Java 21.
- Published modules cannot use Java 22+ language features or APIs (unnamed
  variables, stream gatherers, scoped values, structured concurrency,
  flexible constructor bodies). ADR-008 still governs preview features;
  for published modules it now means none, because a preview class file
  only loads on the exact Java version that compiled it. Code that needs
  them belongs in a server module.
- The server's own classes, jars and images are unchanged and still need
  Java 25. The server now loads Java 21 bytecode for the shared modules,
  which a Java 25 runtime runs as it always has.
- `./gradlew check` needs a Java 21 runtime as well as Java 25. Gradle
  finds an installed one or downloads it.
- Raising the library baseline later is a one-line change to
  `libraryJavaVersion`, and a breaking change for consumers that belongs
  in a major release.
