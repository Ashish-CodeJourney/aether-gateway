---
title: "ADR-029: Audit export sinks: GCS, Azure Blob and OTLP logs"
slug: docs/adr/audit-export-sinks
sidebar:
  order: 29
---

## Context

ADR-013 added audit export to S3-compatible object storage behind
`AuditExportPort` and deferred the OTLP logs adapter. Issue #33 asks for
both object storage and OTLP, and the gateway treats clouds evenly: teams
on Google Cloud or Azure should not need an S3 shim to keep an audit trail.

## Decision

1. **One sink per gateway, chosen by `AETHER_AUDIT_SINK`.** `s3` (the
   default, so existing deployments keep working), `gcs`, `azure-blob` or
   `otlp`. An unknown value or a missing required setting stops startup.
2. **Object stores share the chain.** GCS and Azure Blob are two more
   `ObjectStore` adapters behind the same `BufferedAuditExporter`, so the
   hourly JSON Lines files, the SHA-256 chain and the delivery and metrics
   behaviour are identical across all three stores. Only the upload call
   differs:
   - GCS uses the JSON API multipart upload, with the two hashes set as
     custom object metadata. It authenticates with Google Application
     Default Credentials, the same chain Vertex uses; `AETHER_AUDIT_GCS_AUTH=none`
     sends no token, for emulators.
   - Azure Blob uses Put Blob with Shared Key signing. Azure metadata names
     must be identifiers, so the hashes are stored as `sha256` and
     `previous_sha256`.
   No cloud SDK is added: each adapter is a plain `HttpClient` call, in line
   with the S3 adapter.
3. **OTLP logs over HTTP/JSON, no logs SDK.** `OtlpLogsAuditExporter`
   batches records from its own bounded buffer and posts them to an
   OTLP/HTTP `/v1/logs` endpoint. Each record is one log record whose body
   is the same JSON line written to object storage, with route, provider,
   model, status and id as attributes. Hand-written OTLP JSON avoids pulling
   in the OpenTelemetry logs SDK for one exporter. OTLP has no file
   boundaries, so it carries no checksum chain; tamper evidence then comes
   from the receiving log store.
4. **Same delivery rules for every sink.** Bounded buffer, retries with
   doubling backoff, records dropped and counted on overflow or failure,
   and the same `aether.audit.records.exported` and
   `aether.audit.records.failed` counters. Body capture and redaction are
   unchanged.
5. **Secrets stay out of logs and errors.** Tokens, account keys and OTLP
   header values are never logged or put in exception messages; the
   settings records mask them in `toString`.

## Consequences

- GCS, Azure Blob and OTLP are covered by integration tests against
  fake-gcs-server, Azurite and the OpenTelemetry Collector in Testcontainers,
  next to the existing MinIO test.
- Only one sink can be active at a time. Sending to two needs two
  gateways or a collector fan-out.
- The Azure adapter supports Shared Key only; SAS tokens and Entra ID are
  not supported.
