---
title: "ADR-040: The embedding model is pinned, verified and carried in the full-mode image"
slug: docs/adr/bundled-pinned-embedding-model
sidebar:
  order: 40
---

## Status

Accepted. Narrows [ADR-007](007-spring-ai-scope-embeddings-only.md):
`spring-ai-transformers` is still the dependency that brings ONNX Runtime
and the tokenizer, but its `TransformersEmbeddingModel` is no longer used.

## Context

The semantic cache embeds each prompt with `all-MiniLM-L6-v2` (384
dimensions), run in process. Up to release 1.6.0 a full-mode gateway
fetched what that needs the first time it started:

- `model.onnx` (90 MB) and `tokenizer.json`, from the `main` branch of the
  `spring-ai` repository on GitHub. A branch is not a fixed file: whatever
  was there that day was loaded, with no check of what it was.
- DJL's PyTorch native library (about 440 MB unpacked), from
  `publish.djl.ai`. Spring AI's embedding class used it for one step,
  averaging the token vectors.

Loading happened while the application context was built, so a gateway
that could not reach GitHub did not start at all
([#217](https://github.com/Ashish-CodeJourney/aether-gateway/issues/217)):
not in an air-gapped cluster, not behind an egress policy that allows only
provider APIs, and not during a GitHub outage. One optional feature decided
whether chat requests could be served. The workaround was a volume holding
both downloads, which every deployment had to get right and which still
needed the network once.

## Decision

1. **One file pins the model.** `aether-gateway/embedding-model.lock` lists
   each file's SHA-256, size, name and source. The source is a commit of
   the `spring-ai` repository (the `v2.0.0` release), never a branch. The
   gateway reads the lock file from its own jar; the image build and
   `fetch-embedding-model.sh` read the same file from the repository.

2. **Nothing unverified is loaded.** Every copy of the two files is checked
   against its pinned SHA-256 before use, wherever it came from: the image,
   a directory the operator supplies, a download, a mirror, a cache left by
   an earlier release. A file that does not match is refused. That is
   treated as a security event, not as a transport failure: it is logged at
   `ERROR`, it is never retried, and a download that exceeds the pinned
   size is abandoned without being kept. The one exception is a file in
   the operator's directory that is shorter than pinned and changed within
   the last minute: that is a copy still arriving, and it is tried again.

3. **The full-mode image carries the files.** A Dockerfile stage runs
   `fetch-embedding-model.sh`, which fails the build on a mismatch, and the
   `full` target copies the result to `/opt/aether/embedding-model`, owned
   by root and read-only. The image sets
   `AETHER_CACHE_EMBEDDING_MODEL_DIR` to that path. It is deliberately not
   under `/onnx-cache`, where deployments written for earlier releases
   mount a volume that would hide it. The lite image does not carry the
   model, because [lite mode](010-lite-mode.md) has no semantic cache.

4. **The gateway looks in a fixed order.**
   1. `aether.cache.embedding.model-dir`, when set: that directory and
      nothing else. No network connection is made.
   2. Otherwise the download directory
      (`aether.cache.onnx-resource-cache-dir`), including the layout
      releases up to 1.6.0 left there, if the files verify.
   3. Otherwise a download, from `aether.cache.embedding.mirror-url` when
      set and from the pinned source when not, verified and then kept in
      the download directory.

5. **A missing model does not stop the gateway.** If the model cannot be
   loaded, the gateway starts with semantic matching off: routes with a
   semantic cache serve exact matches only. It logs one `WARN` naming the
   cause and the settings that fix it, reports the state in
   `/actuator/health/semantic-cache` and in the
   `aether_gateway_semantic_cache_state` metric, and retries in the
   background with a doubling delay. Readiness is not affected and no
   request waits for the model. `aether.cache.semantic.required=true`
   restores the old behaviour for deployments that would rather not start.
   `aether.cache.semantic.enabled=false` turns semantic matching off, and
   then the model is neither loaded nor downloaded.

6. **The gateway runs the model itself.** `EmbeddingGenerator` calls ONNX
   Runtime and the Hugging Face tokenizer directly and averages the token
   vectors in plain Java. Nothing loads DJL's PyTorch engine any more, so
   there is no second download and nothing specific to a CPU architecture
   to carry. Measured on twelve texts against the previous implementation:
   identical for short inputs, and at most 1.2e-7 apart per component
   (cosine similarity 1.0 to twelve places) for long ones. An integration
   test pins the dimension and a known embedding, so a change of model or
   of arithmetic fails the build.

## Consequences

- The full-mode image grows by the size of the two files, 91 MB
  uncompressed (628 MB to 719 MB). The lite image is unchanged. Bundling
  PyTorch as well would have added about 440 MB more and tied the image to
  one architecture.
- A full-mode container starts with no route to the internet and in a few
  seconds. CI proves it on every pull request: `offline-start-smoke.sh`
  runs the image on a Docker network with no way out and expects a
  semantic cache hit.
- A gateway that starts without the model is quieter about it than before:
  the operator has to look at the log, the health group or the metric. The
  metric is the thing to alert on.
- While the model is missing, responses on semantic routes are stored
  without an embedding. They remain exact-match entries until they expire,
  also after the model has loaded.
- Replicas load the model independently, so during a partial outage some
  may match semantically while others do not.
- The tokenizer's native library still ships inside its jar and is
  unpacked at startup into DJL's cache directory (`DJL_CACHE_DIR`, else
  `~/.djl.ai`, else the temporary directory). That needs a writable
  directory but no network. The gateway asks for the CPU build
  (`RUST_FLAVOR=cpu`) unless told otherwise, so a host with a GPU does not
  trigger a download of the CUDA build.
- The checksums cover the model and the tokenizer definition. Jars,
  including ONNX Runtime and the tokenizer library, are covered by the
  build's dependency resolution as before.
- `pytorch-engine` remains on the classpath as a transitive dependency of
  `spring-ai-transformers`. It is not loaded.

### Changing the model

Every vector in a deployment's cache was computed with the pinned files,
so a change of model is a breaking change for stored entries, not a routine
bump.

1. Edit the two lines of `aether-gateway/embedding-model.lock`: the source
   URL at an immutable revision, the SHA-256 and the size in bytes.
2. Run `./gradlew :gateway-cache:integrationTest --tests
   '*EmbeddingModelPinIntegrationTest*'`. With different files it fails;
   update its expected values only once the change is intended.
3. Decide what happens to existing cache entries (a migration that clears
   them, or a release note telling operators to), and re-run the threshold
   experiments in `benchmark/`, since thresholds are tuned per model.

The image build, the fetch script and CI's model cache key all read the
lock file, so nothing else needs editing.

## Alternatives considered

- **Bundle the PyTorch library too.** Keeps Spring AI's class, costs about
  440 MB per image and per architecture, and leaves a native library in
  the image that does one average. Rejected in favour of doing the average
  in Java.
- **Keep downloading, into a volume.** What releases up to 1.6.0 did. The
  first start still needs the network, and every deployment has to
  configure the volume.
- **Put the model in the jar.** `gateway-cache` is published to Maven
  Central; a 90 MB resource there would reach every consumer of the
  library.
- **Fail fast by default.** Simple and loud, but it makes the availability
  of chat depend on an optional cache. Kept as an opt-in
  (`aether.cache.semantic.required`).
