# syntax=docker/dockerfile:1
# Dependencies and plugins are resolved in the `deps` stage, a layer that
# only the Gradle build files invalidate. It is part of the image layer
# cache, so CI's exported cache (type=gha) carries it between runs; a
# cache mount would start empty on every hosted runner. The build itself
# then runs --offline.
# Build context is the repository root (see docker-compose.yml), so both
# aether-gateway/ and db/ (Flyway's source of truth, copied onto the
# classpath at build time, see gateway-proxy/build.gradle.kts) are
# visible.

FROM eclipse-temurin:25-jdk-alpine AS manifests
WORKDIR /workspace/aether-gateway
COPY aether-gateway ./
RUN find . -name '*.gradle.kts' -o -name gradle.properties -o -name gradlew -o -path './gradle/*' -type f > /tmp/files \
    && mkdir /manifests && tar -cf - -T /tmp/files | tar -xf - -C /manifests

FROM eclipse-temurin:25-jdk-alpine AS deps
WORKDIR /workspace/aether-gateway
COPY --from=manifests /manifests ./
RUN ./gradle/retry-transport.sh ./gradlew -I gradle/resolve-dependencies.gradle resolveDependencies --no-daemon

FROM deps AS build
COPY db /workspace/db
COPY aether-gateway ./
# Release builds pass RELEASE_VERSION (the tag name, e.g. v1.4.1; a leading v is stripped) so `aether --version`
# reports it; left empty, the CLI reports the Gradle dev default.
ARG RELEASE_VERSION=
RUN ./gradlew :gateway-proxy:bootJar :gateway-cli:fatJar --offline --no-daemon -x test -PreleaseVersion="${RELEASE_VERSION#v}"

# Phase 08 (M5) fix: `extract --layers` on Spring Boot 4.1 produces an
# empty spring-boot-loader/ directory (a real, reproduced upstream
# packaging bug - the layers.idx correctly maps "spring-boot-loader" to
# the jar's bare "org/" prefix, but the tool's layered extraction does
# not actually populate it, so the resulting image's Main-Class,
# JarLauncher, is missing and the container fails immediately with
# "Could not find or load main class"). Plain (non-layered) `extract`
# does not hit this bug: it produces a lib/ directory of dependency
# jars plus a thin application jar (loader classes included), which
# still gets the same PRD section 17.1 caching benefit - lib/ rarely
# changes and is copied in its own layer, so app-only rebuilds stay
# fast - via a different, correctly-working directory split.
FROM build AS extracted
WORKDIR /workspace/aether-gateway
RUN java -Djarmode=tools -jar gateway-proxy/build/libs/gateway-proxy.jar extract --destination /extracted

# Phase 07/08 (M4/M5) fix: NOT eclipse-temurin:25-jre-alpine here,
# deliberately, unlike mock-provider's Dockerfile. The ONNX Runtime
# native library (spring-ai-transformers' embedding model, F4.3) is a
# glibc binary using glibc's "fortified" libc symbols (e.g.
# __vsnprintf_chk); Alpine's musl libc has no glibc at all, and even
# gcompat (Alpine's glibc-compatibility shim) does not cover the
# fortified symbol set, so the container died with "Error relocating
# libonnxruntime.so: __vsnprintf_chk: symbol not found" even after
# installing every musl-compatibility package that got it past the
# earlier missing-library errors. Rather than keep chasing individual
# missing glibc symbols on a fundamentally incompatible libc, this uses
# eclipse-temurin's real-glibc (Debian-based) image, which the ONNX
# native library works with unmodified. Larger image than Alpine, but
# correctness over image size. mock-provider has no embedding
# dependency and stays on Alpine.
FROM eclipse-temurin:25-jre AS base
# Trivy (CI) catches real, fixed-upstream HIGH/CRITICAL CVEs in the base
# image's own OS packages that the temurin image tag hasn't picked up
# yet - upgrading at build time pulls patched versions in without
# waiting for a new base image tag (same fix as mock-provider's
# Dockerfile, apt's equivalent of apk upgrade).
RUN apt-get -o Acquire::Retries=3 update && apt-get -o Acquire::Retries=3 upgrade -y \
    && apt-get -o Acquire::Retries=3 install -y --no-install-recommends wget \
    && rm -rf /var/lib/apt/lists/*
RUN groupadd -r aether && useradd -r -g aether aether
# Deployments written for releases up to 1.6 mount a volume at
# /onnx-cache, where the gateway used to download the embedding model.
# The model now ships in the image (see the embedding-model stage), and
# the volume is only written to when an operator turns that off. The
# directory stays, owned by the gateway user, because a fresh named
# volume copies the ownership of the image's directory at its mount
# point; without it Docker creates the mount point as root.
RUN mkdir -p /onnx-cache && chown aether:aether /onnx-cache
WORKDIR /app
COPY --from=extracted /extracted/lib/ ./lib/
COPY --from=extracted /extracted/gateway-proxy.jar ./gateway-proxy.jar
# The aether CLI (docs/cli.md), so `docker exec <container> aether ...`
# works. The launcher finds the jar at ../lib/aether-cli.jar.
COPY --from=build /workspace/aether-gateway/gateway-cli/build/libs/aether-cli.jar /usr/local/lib/aether-cli.jar
COPY aether-gateway/gateway-cli/bin/aether /usr/local/bin/aether
USER aether
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=5 \
    CMD wget -q -O- http://localhost:8080/healthz || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "--enable-native-access=ALL-UNNAMED", "-jar", "gateway-proxy.jar"]

# ADR-010 lite mode: the same jar with every store in memory - no
# Postgres, no Redis, no embedding model - so a single `docker run` is a
# working gateway. Bundles a default routing policy (an in-process echo
# route plus OpenAI/Gemini/Anthropic routes that light up when their key
# is set) and the cost model; mount over /app/config/routing.yaml to use
# your own. Single replica only. Nothing survives a restart unless
# AETHER_LITE_DATA_DIR points at a mounted volume (durable lite mode,
# ADR-010 addendum); /data exists, owned by the gateway user, so a fresh
# named volume mounted there is writable.
# Build with `--target lite`; published as the `:lite` tags.
FROM base AS lite
USER root
RUN mkdir -p /data && chown aether:aether /data
USER aether
COPY aether-gateway/routing.lite.yaml /app/config/routing.yaml
COPY aether-gateway/cost-model.yaml /app/config/cost-model.yaml
ENV SPRING_PROFILES_ACTIVE=lite \
    ROUTING_CONFIG_PATH=/app/config/routing.yaml \
    COST_MODEL_CONFIG_PATH=/app/config/cost-model.yaml

# ADR-040: the semantic cache's embedding model, fetched while the image
# is built so that a container never has to. embedding-model.lock pins
# each file to a commit of its source repository and a SHA-256;
# fetch-embedding-model.sh downloads them and fails the build on a
# mismatch. Only the lock file and the script invalidate this layer.
# Behind a proxy that cannot reach the sources, build with
# --build-arg EMBEDDING_MODEL_MIRROR=<url serving the two files by name>;
# the checksums apply to a mirror as well. Placed after `lite`, which does
# not use the model, so building that target never downloads it.
FROM eclipse-temurin:25-jdk-alpine AS embedding-model
ARG EMBEDDING_MODEL_MIRROR=
COPY aether-gateway/embedding-model.lock aether-gateway/fetch-embedding-model.sh /fetch/
RUN EMBEDDING_MODEL_MIRROR="$EMBEDDING_MODEL_MIRROR" sh /fetch/fetch-embedding-model.sh /embedding-model \
    && chmod 0555 /embedding-model && chmod 0444 /embedding-model/*

# Full mode (Postgres + Redis + semantic cache) stays the last stage, so
# a plain `docker build` without --target - docker-compose.yml, CI, the
# k8s manifests - keeps producing the full-mode image. It carries the
# embedding model at the path the gateway reads before anything else
# (aether.cache.embedding.model-dir), owned by root and read-only: the
# gateway user reads it and nothing at run time needs to write there. It
# is not under /onnx-cache, so a volume mounted there cannot hide it.
FROM base AS full
COPY --from=embedding-model --chown=root:root /embedding-model/ /opt/aether/embedding-model/
ENV AETHER_CACHE_EMBEDDING_MODEL_DIR=/opt/aether/embedding-model
