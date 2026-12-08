---
title: "ADR-015: Batch API ownership and billing"
slug: docs/adr/batch-api-ownership-and-billing
sidebar:
  order: 15
---

## Context

Providers sell asynchronous batch processing at about half price
(OpenAI `/v1/batches`, Anthropic Message Batches, Gemini batch mode,
Bedrock batch inference). Teams want it through the gateway with the
same API keys, budgets and cost tracking (issue #26). A batch differs
from a chat request in three ways that matter here: it lives for hours,
its input and results are files that several later requests refer to by
id, and its token usage is only known when the results exist.

## Decision

1. **OpenAI's batch API is the client contract.** The gateway serves
   `POST /v1/files` (purpose `batch`), `POST /v1/batches`,
   `GET /v1/batches/{id}`, `POST /v1/batches/{id}/cancel` and
   `GET /v1/files/{id}/content`. Providers that speak another format get
   a translating adapter behind the same port, so clients see one shape
   whichever provider runs the batch.
2. **A provider-neutral port.** `ProviderAdapter#batches()` returns an
   optional `BatchCapability` (upload input, create, retrieve, cancel,
   results). Input handed to it is OpenAI batch JSONL with each line's
   model already set to the provider's model; results come back in
   OpenAI's output format with their token usage summed. Adapters
   without a batch API return empty.
3. **One provider per batch.** On upload the gateway resolves the route
   alias named in every line's `body.model` (all lines must agree) to
   the first chain member whose adapter has a batch API, and the batch
   stays there. There is no failover mid-batch.
4. **Gateway ids and per-key ownership.** The gateway issues its own
   file and batch ids and keeps the mapping to the provider's ids, the
   provider, route, model and owning key in `batch_file` and
   `batch_job` (Postgres migration V15, lite SQLite schema 12, or memory
   in lite mode without a data directory). Every lookup is filtered by
   the caller's key, and an id owned by another key answers `404`, so
   ids cannot be probed. Provider ids never reach the client.
5. **Bill on first download.** Usage is billed when a results file is
   first downloaded: the summed tokens are reconciled into the key's
   monthly token budget and one request-log entry is written with the
   cost at batch prices. An atomic claim on the file row makes a second
   download free. Batch prices are the model's prices less a per-model
   `batchDiscount` in `cost-model.yaml`, default `0.5`.

## Consequences

- Any OpenAI SDK's batch calls work against the gateway unchanged.
- Usage of a batch whose results are never downloaded is not billed;
  a background poller that fetches results when a batch completes is
  the follow-up that closes this gap.
- A batch is not checked against the remaining budget when it is
  submitted. Reserving its estimated tokens for the life of a batch
  needs a reservation that outlives the current five-minute one, and is
  left to a later increment, together with the Anthropic-compatible
  `/v1/messages/batches` endpoint, adapters for Anthropic, Gemini,
  Vertex and Bedrock, batch metrics, and admin and console views.
