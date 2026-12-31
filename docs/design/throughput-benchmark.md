---
title: "Throughput benchmark"
---

How the gateway's overhead and throughput are measured, against the
LiteLLM proxy and between two versions of Aether. This page describes the
method; it deliberately contains no results. The harness is
[`benchmark/compare/`](https://github.com/Ashish-CodeJourney/aether-gateway/tree/trunk/benchmark/compare)
and its output is written to an untracked folder. CI does not run it.

## Running it

It needs Linux, Docker, Python 3.8 or later, `make` and `git`, and at least
12 logical CPUs with the default pinning. Nothing calls a real provider and
no real key is used.

```bash
make bench-compare                  # Aether against LiteLLM, several hours
BENCH_QUICK=1 make bench-compare    # checks that the harness works, about 15 minutes

# One version of Aether against another. BENCH_BASE_REF takes a comma
# separated list, each entry optionally with its modes (lite+full).
BENCH_BASE_REF=<sha>:lite+full,<sha>:lite make bench-compare
AETHER_REF=<sha> BENCH_BASE_REF=<sha> make bench-compare
```

`AETHER_REF` is the version under test (default: the checkout). A ref is
built into an image in a temporary git worktree. `AETHER_IMAGE_LITE` and
`AETHER_IMAGE_FULL` use an existing image instead.

The output folder (`BENCH_OUT`, default `benchmark/compare/out/<time>`)
holds `summary.md`, `environment.json`, `closing.json`, one JSON file per
measured window under `results/`, and the proxies' logs. A run that is
interrupted continues where it stopped when started again with the same
`BENCH_OUT`. Its count of requests sent then covers only the last process,
so do not compare it with the request log's rows.

| Variable | Default | Quick | Meaning |
|---|---|---|---|
| `BENCH_LEVELS` | `1,8,32,128,512` | `1,32` | Closed-loop requests in flight |
| `BENCH_RATES` | `100,500` | `100` | Open-loop requests per second |
| `BENCH_WINDOW` | `60` | `5` | Measured seconds |
| `BENCH_WARMUP` | `10` | `3` | Unrecorded seconds before each window |
| `BENCH_REPS` | `3` | `1` | Repetitions |
| `BENCH_SEARCH` | `1` | `1` | `0` skips the highest-sustained-rate search |
| `BENCH_SEARCH_VARIANTS` | all | `aether-lite,head-lite` | Variants the search is run for |
| `BENCH_P99_BOUND_MS` | `250` | `250` | The p99 a sustained rate must stay within |
| `BENCH_CPUS`, `BENCH_MEMORY` | `2`, `4g` | | Limits of the proxy under test |
| `BENCH_PROXY_CPUSET`, `BENCH_LOAD_CPUSET`, `BENCH_STUB_CPUSET`, `BENCH_STORES_CPUSET` | see below | | CPU pinning |
| `BENCH_BULKHEAD` | `10000` against LiteLLM, unset between versions | | Aether's `AETHER_ROUTING_BULKHEAD_MAX_CONCURRENT_CALLS` |
| `BENCH_DELAY`, `BENCH_GAP`, `BENCH_CHUNKS` | `10ms`, `2ms`, `20` (between versions: `0ms`, `0ms`, `20`) | | Mock upstream timing |
| `BENCH_VARIANTS` | all | | Comma-separated names, to run a subset |
| `BENCH_QUIET_CORES`, `BENCH_FOREIGN_CORES` | `1.0`, `1.5` | | Cores of other work tolerated before and during a window |
| `BENCH_RETRIES`, `BENCH_QUIET_WAIT` | `5`, `3600` | -, `0` | Retakes of a disturbed window; seconds to wait for a quiet machine |
| `BENCH_MODEL_VOLUME` | unset | | A Docker volume holding the embedding model, for full mode of releases whose image downloads it at startup |
| `BENCH_SUBNET` | `198.18.178.0/24` | | The internal network; not a private range, so that gateways without a provider host allow-list accept the mock |

## What is measured

The load generator talks to the proxy under test, which talks to a mock
upstream. The same generator also talks to the mock upstream directly; that
`direct` variant is the baseline. All containers share one internal Docker
network, which has no route out.

- **Closed loop**: a fixed number of requests in flight. It gives peak
  throughput at that concurrency. Its latencies suffer from coordinated
  omission (a slow proxy is offered less load), so read latency from the
  open loop.
- **Open loop**: requests are sent at a constant rate whether or not earlier
  ones were answered, and latency is counted from the moment a request was
  due, not from when it left. More than 4,000 in flight counts as dropped.
- **Added latency**: the proxy's percentile minus the direct percentile of
  the same repetition and load. It is a difference of percentiles, not the
  percentile of per-request differences.
- **Highest sustained rate**: the highest open-loop rate found, by
  increasing and bisecting, with no errors, nothing dropped, at least 99% of
  the offered rate completed and p99 within the bound, confirmed over a full
  window.
- **Streams**: time to the first chunk that carries text, and total time. A
  stream counts as answered only with text and a final `[DONE]`.
- **Memory**: resident (anonymous) memory of the proxy's cgroup, idle after
  startup, peak and mean in each window, and after the load. **CPU**: cgroup
  CPU time over the window, in cores. Postgres and Redis are measured
  separately and are not part of the proxy's figures.
- **Request log**: rows in the database after the run against requests
  answered. A shortfall means log rows were dropped.

Variants are interleaved window by window, and their order rotates between
repetitions. A variant that is not being measured is paused
(`docker pause`), so it uses no CPU but keeps its memory; before it is
paused it gets up to 60 seconds to finish any backlog. Every cell reports
the median and the range of the repetitions. Two versions differ only if
their ranges do not overlap; otherwise the verdict is "no difference
measurable". The release gate between versions fails a cell that is more
than 10% worse in requests per second or added p99 with separate ranges,
and calls it inconclusive when it is more than 10% worse inside the spread.

## Other work on the machine

Before each window, while the proxies are idle or paused, the harness waits
until the machine uses no more than the tolerated cores. During the window it
subtracts its own containers' CPU time from the machine's; if more than the
tolerated amount is left over, the window is discarded and taken again. Each
window's file records `uptime` and the CPU use of containers that are not the
benchmark's.

## Settings

Containers and pinning (logical CPUs; on the reference machine `n` and
`n+6` are the two threads of one core, so check `lscpu -e` on yours):

| Container | CPUs | Memory |
|---|---|---|
| Proxy under test | `0,1`: two cores, their sibling threads left idle; `--cpus 2` | 4 GiB, no swap |
| Postgres and Redis | `2,8` | unlimited |
| Mock upstream | `3,9` | unlimited |
| Load generator | `4,5,10,11` | unlimited |

With `BENCH_CPUS=4` the proxy gets `0-3`, the stores and the upstream share
`4,10`, and the generator gets `5,11`.

The mock upstream answers in the OpenAI format after a fixed delay; a stream
is 20 chunks, a fixed gap apart. The `direct` rows show how far it and the
generator can go.

### Reference machine

Intel Core i7-10750H (6 cores, 12 threads, 2.6 GHz base, 5.0 GHz turbo),
31 GiB of RAM, Linux 5.15.0-117, Docker 26.1.3 with cgroup v1: a laptop, not
a server. `environment.json` records the machine of each run.

### Versions

| What | Pinned to |
|---|---|
| LiteLLM | `ghcr.io/berriai/litellm:v1.116.0`, digest `sha256:3da50b8ad7c69c7188b1da1bde3c42f0b60d87abdf4d931a374e916dfc041c31` |
| Postgres | `pgvector/pgvector:pg17` |
| Redis | `redis:8` |
| Load generator and upstream | built from `benchmark/compare/loadgen` (Go 1.26) |
| Aether | built from the checkout or the ref given, recorded in `environment.json` |

### Variants

Both proxies authenticate every request by API key. Neither has a cache or
guardrails switched on. Retries, circuit breakers and timeouts are each
product's defaults. Both are given the same price for the mock model, so
spend is computed for real.

| Variant | Settings | Request log |
|---|---|---|
| `aether-lite` | lite mode, no Postgres or Redis, bootstrap key, bulkhead 10000 | kept in memory, last 10,000 requests; cannot be switched off |
| `aether-full` | full mode, Postgres and Redis, a key created through the admin API without limits, semantic cache off, bulkhead 10000 | one row per request in Postgres; cannot be switched off |
| `litellm-default` | the model list only: 1 worker, default logging, master key | none (no database) |
| `litellm-production` | 2 workers (one per CPU), `LITELLM_MODE=PRODUCTION`, `LITELLM_LOG=ERROR`, `set_verbose: false`, `json_logs: true`, `request_timeout: 600`, `disable_error_logs: true`, master key | none (no database) |
| `litellm-db` | as production, plus Postgres, a virtual key, `proxy_batch_write_at: 60`, `database_connection_pool_limit: 10` | spend logs in Postgres |

The production settings follow LiteLLM's
[production guide](https://docs.litellm.ai/docs/proxy/prod). All LiteLLM
variants set `LITELLM_LOCAL_MODEL_COST_MAP=True`, because the network has no
route out. LiteLLM
is run as the image ships, which includes its default HTTP server and
connection limits. The pairs to compare are `aether-lite` with the two LiteLLM
variants without a database, and `aether-full` with `litellm-db`. The
configuration files are in `benchmark/compare/config/`.

Between two versions of Aether the variants are `head-<mode>` and
`base-<sha>-<mode>`, each full-mode one with its own database. They run with
the default bulkhead, because builds before the setting existed have 50
built in: keep the levels at 32 or below when such a build is compared, and
set `BENCH_BULKHEAD` to compare two later builds above 50.

### Where the comparison is not like for like

- Aether's bulkhead allows 50 calls in flight per provider by default and
  refuses the rest. LiteLLM has no such limit, so the comparison raises it
  to 10000. An installation left on the default behaves differently above 50
  concurrent calls.
- LiteLLM's guide suggests 4 GiB of memory per CPU; both sides get 4 GiB in
  total, which is less than the guide for two CPUs. `BENCH_MEMORY` changes it
  for both.
- LiteLLM's guide recommends Redis for more than one proxy instance. With
  one instance and keys without limits it is not configured; `aether-full`
  uses Redis.
- Aether's request log cannot be switched off, so there is no Aether variant
  matching LiteLLM without a database exactly. Aether does that extra work.
- Both write their request or spend log in the background, in batches of
  their own size and timing. Releases of Aether up to 1.6.0 and builds before
  the batched writer write one row at a time and drop rows when their queue
  is full, without counting them; later builds count dropped rows in
  `aether_gateway_request_log_dropped_total`, which `summary.md` shows. A
  dropped row makes database work look cheaper, so read the row counts with
  the throughput.
- Aether is a JVM and compiles while it runs. Each variant gets the same
  warm-up.

## Known limits

- One machine: the generator, the upstream, the stores and the proxy share
  its memory, last-level cache and power budget, even on separate cores.
- Containers talk over a local Docker bridge; a real network would add
  latency that hides part of any difference.
- A mock upstream with one small request and answer. Large prompts, tool
  calls and slow models stress different code.
- Pausing idle variants keeps their memory allocated on the host.
- On a laptop the clock speed changes with temperature. `summary.md` records
  the range, the load average and any other containers that were running.
- Run-to-run variance is part of each result: `summary.md` states the spread
  of closed-loop requests per second across repetitions. Quote it with any
  number.

## Results template

Copy this into wherever results are published. It has no numbers on purpose;
take them from `summary.md`.

Machine: CPU, cores, RAM, kernel, Docker version. Date. Aether ref.
LiteLLM tag. Run-to-run spread.

| Load | Variant | requests/s | added p50 ms | added p95 ms | added p99 ms | first chunk p99 ms | errors | CPU cores | peak RSS MB |
|---|---|---|---|---|---|---|---|---|---|
| | `direct` | | | | | | | | |
| | `aether-lite` | | | | | | | | |
| | `aether-full` | | | | | | | | |
| | `litellm-default` | | | | | | | | |
| | `litellm-production` | | | | | | | | |
| | `litellm-db` | | | | | | | | |

| Variant | highest sustained calls/s | highest sustained streams/s | idle RSS MB | request log rows against requests |
|---|---|---|---|---|
| | | | | |
