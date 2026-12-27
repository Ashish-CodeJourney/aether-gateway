# syntax=docker/dockerfile:1
# Dependencies and plugins are resolved in the `deps` stage, a layer the
# exported CI layer cache keeps; see gateway-proxy/Dockerfile.
# Build context is the repository root (see docker-compose.yml).

FROM eclipse-temurin:25-jdk-alpine AS manifests
WORKDIR /workspace/aether-gateway
COPY aether-gateway ./
RUN find . -name '*.gradle.kts' -o -name gradle.properties -o -name gradlew -o -path './gradle/*' -type f > /tmp/files \
    && mkdir /manifests && tar -cf - -T /tmp/files | tar -xf - -C /manifests

FROM eclipse-temurin:25-jdk-alpine AS deps
WORKDIR /workspace/aether-gateway
COPY --from=manifests /manifests ./
RUN ./gradle/retry-transport.sh ./gradlew -I gradle/resolve-dependencies.gradle :mock-provider:resolveDependencies --no-daemon

FROM deps AS build
COPY aether-gateway ./
RUN ./gradlew :mock-provider:bootJar --offline --no-daemon -x test

# Phase 08 (M5) fix: see gateway-proxy/Dockerfile's comment - `extract
# --layers` produces an empty spring-boot-loader/ directory on Spring
# Boot 4.1 (reproduced, real upstream packaging bug), so the container's
# Main-Class is missing and it fails immediately. Plain `extract`
# avoids the bug and keeps the same dependency/application layer-caching
# split via lib/ + a thin application jar instead.
FROM build AS extracted
WORKDIR /workspace/aether-gateway
RUN java -Djarmode=tools -jar mock-provider/build/libs/mock-provider.jar extract --destination /extracted

FROM eclipse-temurin:25-jre-alpine
# Trivy (CI) catches real, fixed-upstream HIGH CVEs in the base image's
# own Alpine packages (libexpat, p11-kit) that the temurin image tag
# hasn't picked up yet - apk upgrade at build time pulls the patched
# versions in without waiting for a new base image tag. Must run before
# USER aether below: apk needs root.
RUN apk update && apk upgrade --no-cache
RUN addgroup -S aether && adduser -S aether -G aether
WORKDIR /app
COPY --from=extracted /extracted/lib/ ./lib/
COPY --from=extracted /extracted/mock-provider.jar ./mock-provider.jar
USER aether
EXPOSE 8081
HEALTHCHECK --interval=10s --timeout=3s --start-period=15s --retries=5 \
    CMD wget -q -O- http://localhost:8081/healthz || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "mock-provider.jar"]
