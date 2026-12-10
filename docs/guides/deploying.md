---
title: Deploying
description: "Deployment targets: Docker Compose, Kubernetes, and embedding the gateway in a Spring Boot application."
sidebar:
  order: 11
---

## Docker Compose and Kubernetes

Docker Compose (see [Getting Started](../getting-started.md)) is a complete, legitimate deployment target for a single host. For Kubernetes specifically - graceful rolling updates that don't break in-flight streams, autoscaling on the right signal, and the manifests themselves - see [Kubernetes deployment](/docs/design/kubernetes-deployment).

## Embedding the gateway in a Spring Boot application

To use routing, failover and resilience in-process instead of over HTTP, add `aether-spring-boot-starter`. See [Spring Boot starter](/docs/spring-boot-starter/). The starter supports the same provider types as the gateway, including `bedrock-converse` and Vertex with `publisher: google`.
