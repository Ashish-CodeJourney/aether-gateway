---
title: "ADR-025: Batches across every provider, reserved at creation and settled once"
slug: docs/adr/batch-translation-reservation-and-settlement
sidebar:
  order: 25
---

## Context

ADR-015 added OpenAI's batch API for OpenAI-compatible providers, billed
when results were first downloaded. Issue #26 still needed the other
providers with a batch API (Anthropic, Gemini, Vertex, Bedrock), whose
formats are not OpenAI's and most of which have no file API. It also
needed a budget check before a batch runs and billing that does not
depend on a client downloading anything. Two constraints shape the
design. A quota reservation lives for five minutes (ADR-006), but a batch
runs for up to 24 hours. And the translation between OpenAI requests and
each provider's format already exists in the provider adapters.

## Decision

1. **The port speaks domain requests to providers without OpenAI's
   format.** `BatchCapability.storesInput()` says whether the provider
   keeps the input itself. If it does (OpenAI-compatible), the gateway
   uploads the JSONL as before. If it does not, the gateway keeps the
   uploaded input (`batch_file.input_content`), and at creation hands
   the adapter one `BatchRequest` per line (a custom id plus a domain
   `ChatCompletionRequest`). The adapter translates each request with
   its existing chat translation, and returns one `BatchOutcome` per
   line, which the gateway writes out in OpenAI's batch output format.
   Anthropic and Gemini take inline requests. Vertex and Bedrock read
   JSONL from object storage, so they need a bucket (and, for Bedrock,
   a service role). Without one they offer no batch API, rather than
   failing at creation.
2. **Anthropic's Message Batches API is a façade over the same
   pipeline.** Each request's params go through the `/v1/messages`
   request translation into an OpenAI line, and results are translated
   back. Any provider can serve a Message Batch.
3. **Reserve, commit at once, settle once.** At creation the summed
   pessimistic estimate is checked and reserved with
   `QuotaPort.checkAndReserve`. A rejection is a `429` before the
   provider is called. The reservation is then reconciled to itself
   straight away, so it becomes committed usage and cannot expire. When
   the batch ends, one settlement call reconciles the difference
   (`actual - reserved`, negative when the estimate was high) under a
   settlement request id. A batch with no results gives the whole
   estimate back. Two atomic claims guard against double counting:
   `claimSettlement` on the job, and the existing per-file
   `claimUsage`. The file claim stops a results file billed under
   ADR-015 from being billed again. Usage that crosses a month boundary
   settles in the month the batch ends.
4. **A poller settles batches nobody looks at.** A scheduled pass
   refreshes the oldest unsettled batches and settles those that have
   ended. Retrieving a batch does the same. Downloading never bills.
5. **Healthy provider choice.** A provider whose breaker is open is
   skipped when a batch is pinned, the same as on the chat path.

## Consequences

- Billing no longer waits for a download. A batch that ends is
  counted against its key's budget within one poll interval.
- The gateway stores batch input for providers without a file API. It
  is never served back, and it is kept with the batch file row.
- Vertex and Bedrock batches need operator-provided storage and IAM, and
  the gateway does not clean those objects up. Bedrock also enforces a
  minimum batch size, which the gateway relays as the provider's `400`.
- Flyway `V28` and lite schema 23 add the input content, estimate,
  reservation, error file, settlement flag and settled usage columns.
