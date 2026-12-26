---
title: Deploying
description: "Deployment options: one lite container, Docker Compose on a single host, the Kubernetes manifests in k8s/, or embedding the gateway in a Spring Boot application."
sidebar:
  order: 11
---

Four ways to run the gateway, from smallest to largest. Whichever you pick, go through the [production checklist](production.md) before real traffic reaches it.

| Option | State | Replicas | Good for |
|---|---|---|---|
| [Lite container](#a-single-lite-container) | Memory, or one SQLite file | One | Evaluation, small internal use |
| [Docker Compose](#docker-compose-on-one-host) | Postgres + Redis | One host | A single server |
| [Kubernetes](#kubernetes) | Postgres + Redis | Many | Production |
| [Spring Boot starter](#embedding-in-a-spring-boot-application) | Your app | Your app's | JVM apps that want routing in-process |

There is no Helm chart; the Kubernetes option is plain manifests.

## Images

Published on Docker Hub as [`ashishvaghelaa/aether-gateway-proxy`](https://hub.docker.com/r/ashishvaghelaa/aether-gateway-proxy):

| Tag | Contents |
|---|---|
| `1.6.0`, `1.6`, `latest` | Full mode (needs Postgres and Redis) |
| `1.6.0-lite`, `1.6-lite`, `lite` | Lite mode, with a bundled `routing.yaml` and `cost-model.yaml` |
| `edge`, `edge-lite` | Latest `trunk` build |

Pin an exact version in anything you deploy.

## A single lite container

[Stable](feature-status.md#stable)

```bash
docker run -d --name aether -p 8080:8080 \
  -e AETHER_ADMIN_API_KEY="$(openssl rand -hex 32)" \
  -e AETHER_LITE_DATA_DIR=/data -v aether-data:/data \
  -e OPENAI_API_KEY \
  -v "$PWD/routing.yaml:/app/config/routing.yaml:ro" \
  ashishvaghelaa/aether-gateway-proxy:1.6.0-lite
```

- `AETHER_LITE_DATA_DIR` keeps keys, prompts, the request log, budgets and the exact-match cache in one SQLite file on the volume. Never point two containers at the same directory.
- Lite mode does not support more than one replica, or overlapping rolling deploys; in Kubernetes use `replicas: 1` and the `Recreate` strategy.
- `docker-compose.lite.yml` in the repository does the same with a named volume (`make lite`).

See [Lite mode](../design/lite-mode.md) for the support matrix and [Getting started](../getting-started.md#your-own-providers-and-routes) for mounting `routing.yaml`.

## Docker Compose on one host

[Stable](feature-status.md#stable)

`docker-compose.yml` runs the gateway with Postgres + pgvector, Redis, two mock providers, Prometheus and Grafana:

```bash
git clone https://github.com/Ashish-CodeJourney/aether-gateway.git && cd aether-gateway
docker compose up -d
curl http://localhost:8080/actuator/health
```

It is set up as a local demo. To run it for real on one host:

- In a `docker-compose.override.yml` (or the file itself), remove `AETHER_SECURITY_ALLOW_ANONYMOUS: "true"` and replace the hard-coded `AETHER_ADMIN_API_KEY` and `GATEWAY_DB_PASSWORD` demo values. Provider keys such as `OPENAI_API_KEY` are passed through from your shell or a root `.env` file.
- Mount your own routing file at `/config/routing.yaml` in place of `routing.docker.yaml`, and drop the mock providers and their routes.
- Put a TLS-terminating reverse proxy in front, and don't publish the Postgres, Redis, Prometheus and Grafana ports.
- Back up the Postgres volume.

## Kubernetes

[Beta](feature-status.md#beta) · Rolling updates were measured on a single-node kind cluster, not in CI or on a managed cluster.

The manifests in [`k8s/`](https://github.com/Ashish-CodeJourney/aether-gateway/tree/trunk/k8s) deploy the gateway into the `aether-gateway` namespace:

| File | What it is | For production |
|---|---|---|
| `00-namespace.yaml` | Namespace | Keep |
| `01-postgres.yaml`, `02-redis.yaml` | In-cluster Postgres and Redis, no persistence or backups | Replace with managed or operated services |
| `03-mock-provider.yaml` | Two mock providers | Drop |
| `04-configmap.yaml` | `routing.yaml` and `cost-model.yaml` | Your routes and providers |
| `05-secret.yaml` | Admin key and DB password (dev values) | Replace with a Secret from your secrets tooling |
| `10-gateway-deployment.yaml` | Gateway Deployment (3 replicas) and Service, with probes and graceful drain | Keep; set image tag, resources, provider key env vars |
| `11-gateway-pdb.yaml` | PodDisruptionBudget | Keep |
| `12-gateway-hpa.yaml` | Autoscaling on in-flight streams | Needs Prometheus Adapter |
| `13-gateway-networkpolicy.yaml` | Ingress allowed from anywhere | Scope to your ingress controller |
| `14-gateway-servicemonitor.yaml` | Prometheus scraping | Needs the Prometheus Operator |

```bash
kubectl apply -f k8s/
kubectl -n aether-gateway rollout status deploy/gateway
kubectl -n aether-gateway port-forward svc/gateway 8080:8080
```

Provider keys go into the Secret and are exposed as env vars of the same name as each provider's `apiKeyEnvVar`. After changing the ConfigMap, `kubectl apply` it and call `POST /admin/routes/reload` on each replica, or restart the Deployment. Anonymous access is off, so create an API key through the admin API before sending requests. No Ingress is included; add one for your controller, with TLS, exposing `/v1/*` only.

Why the drain, probes, memory settings and autoscaling signal are set as they are: [Kubernetes deployment](../design/kubernetes-deployment.md).

## Embedding in a Spring Boot application

[Beta](feature-status.md#beta) · Routing, failover and resilience only.

To use routing, failover and resilience in-process instead of over HTTP, add `aether-spring-boot-starter`. See [Spring Boot starter](../spring-boot-starter.md). The starter supports the same provider types as the gateway, including `bedrock-converse` and Vertex with `publisher: google`.
