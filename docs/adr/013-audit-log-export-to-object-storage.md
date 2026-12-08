---
title: "ADR-013: Tamper-evident audit export to S3-compatible object storage"
slug: docs/adr/audit-log-export-to-object-storage
sidebar:
  order: 13
---

## Context

Regulated teams need a long-term record of LLM usage that lives outside
the gateway's own database: the request log (`request_log` in Postgres,
or the bounded lite-mode log) is partitioned, prunable and writable by
anyone with database access, so it is not evidence on its own. The
record has to be tamper-evident, must never contain secrets, may contain
prompt and response bodies only when an operator opts in for a key, and
must not slow down or fail a request when the destination is down.

## Decision

1. **A driven port fed from the same point as the request log.**
   `AuditExportPort` in `gateway-core` takes the `RequestLogEntry` the
   controller has just logged plus a `RequestContent` (prompt and
   response text). `ChatCompletionController` and `EmbeddingsController`
   call it right after `RequestLogPort.log`, so every logged request is
   exported with exactly the same metadata: key id, route, provider,
   upstream model, tokens, cost and savings, latency, attempt count,
   failover chain, status and error code (which covers quota, session
   and PII-block refusals), session id and cache status. Raw API keys,
   provider credentials and the PII vault never reach the port.
2. **Body capture is per key, off by default, and always redacted.**
   `AuditRecords.of` (pure, in `gateway-core`) keeps the bodies only
   when the key id is listed in `AETHER_AUDIT_CAPTURE_BODIES_FOR_KEYS`,
   and then runs them through `PiiRedactor` with every category
   enabled, whatever the key's own PII policy is. The export therefore
   holds the placeholder form (`[EMAIL_1]`) and never an original value.
   With capture off, the record has no `prompt` or `response` field at
   all.
3. **Hourly JSONL files linked by a SHA-256 chain.** `AuditChain` is a
   pure, immutable state machine. Records are bucketed by the hour of
   their `createdAt`; a file is sealed when a record for a later hour
   arrives, when the hour has ended (checked once a second), when it
   reaches `AETHER_AUDIT_MAX_RECORDS_PER_FILE`, or on shutdown. Each
   file is:

   ```
   {"type":"header","sequence":N,"hour":"…","previousSha256":"<sha of file N-1>"}
   {"type":"request", …}            one line per record
   {"type":"trailer","records":n,"sha256":"<sha256 of every byte above>"}
   ```

   The first file of a chain links to 64 zeros. The checksum and the
   previous checksum are also sent as `x-amz-meta-sha256` and
   `x-amz-meta-previous-sha256`. Object keys are
   `<prefix>/<instance>/<process start>/yyyy/MM/dd/HH/<sequence>.jsonl`,
   so each replica and each process start keeps its own chain, a restart
   can never overwrite an earlier file, and listing one process-start
   prefix in key order walks one chain.
   Verifying is: recompute each file's hash, compare it with its trailer,
   and check that each header names the previous file's hash. A deleted,
   edited or reordered file breaks the chain.
4. **A minimal S3 client, signed with the existing SigV4 signer.** The
   exporter needs a single `PUT Object` call, path-style, which works
   against AWS S3, MinIO, Ceph, R2 and other S3-compatible stores. The
   AWS SDK would bring its own HTTP stack and retry policy for one call,
   the same trade-off ADR-011 rejected for Bedrock. The JDK-only
   `SigV4Signer` (with `SigV4Request`, `SigV4Scope`, `AwsCredentials`)
   moves from `gateway-providers` to `gateway-core`
   (`com.aether.gateway.core.sigv4`): driven adapters may not depend on
   each other (ArchUnit `drivenAdaptersDoNotDependOnEachOther`), and the
   signer is a set of pure functions over JDK crypto with no framework or
   I/O, which is exactly what `gateway-core` is allowed to contain. A new
   Gradle module for four small classes was considered and rejected as
   more build surface for no extra isolation.
5. **Buffered, retried, and never on the request path.**
   `BufferedAuditExporter` puts the record on a bounded queue
   (`AETHER_AUDIT_BUFFER_CAPACITY`) and returns. One background thread
   renders, redacts, rolls and uploads. Uploads are retried with
   exponential backoff (`AETHER_AUDIT_MAX_ATTEMPTS`, `AETHER_AUDIT_BACKOFF`),
   the same scheme as budget-alert webhooks. A full buffer drops the
   record instead of blocking the caller. Outcomes are counted in
   `aether_audit_records_exported_total` and
   `aether_audit_records_failed_total{reason="upload"|"buffer_full"}`.
   A file that still fails after every attempt is dropped and its
   records are counted as failed; the next file still links to its
   checksum, so the gap is visible to a verifier rather than hidden.
6. **Both modes.** The exporter needs no database or Redis, so lite and
   full mode get the same behaviour. It is off unless
   `AETHER_AUDIT_ENABLED=true`, and the gateway refuses to start if it
   is enabled without an endpoint, bucket and credentials.
7. **Retention is the bucket's job.** The gateway never deletes exported
   objects. Operators set retention with bucket lifecycle rules and,
   for write-once guarantees, S3 Object Lock.

## Consequences

- One more thread and up to `AETHER_AUDIT_BUFFER_CAPACITY` records of
  memory per replica when enabled; nothing when disabled.
- Records are exported at most once. Anything still buffered when a
  process is killed without a graceful shutdown is lost, and the
  failed-records counter is the signal to alert on.

## Deferred

- **OTLP logs adapter.** It needs the OpenTelemetry logs SDK and exporter
  wiring the gateway does not have yet (traces go through Micrometer
  Tracing). The port is ready for a second adapter.
- **Chain continuity across restarts.** Each process start begins a new
  chain at the genesis hash under its own process-start prefix. Reading
  the previous run's last checksum at startup would join them.
- **Per-key capture in the key store and admin API.** Capture is
  configured by environment variable for now.
- **Streamed response bodies and embeddings inputs.** Streamed chat and
  embeddings requests export metadata only.
- **Spooling to disk** for outages longer than the retry window, and an
  `aether audit verify` CLI command.
