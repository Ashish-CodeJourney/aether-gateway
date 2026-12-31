# Contributing to Aether Gateway

Thanks for considering a contribution. The existing conventions below are
deliberate and reasonably strict - please follow them rather than working
around them.

## Before you start

For anything more than a trivial fix, open an issue first describing what
you want to change and why. It saves everyone time if a PR's direction gets
agreed on before the work is done.

**Taking an issue.** Comment on the issue with what you plan to do, then
wait for a maintainer to answer before you start. A comment that claims an
issue is a request, not an assignment: until a maintainer has agreed, the
issue is open to anyone, the maintainers included, and a pull request for
it may be closed without review.

**One thing at a time.** Until you have had a few pull requests merged
here, keep to one open pull request, and take the next issue when that one
is merged or closed. Every pull request is read and run by a person, and a
queue of them does not get that attention any faster.

**Ask first for these, always.** Changes to `.github/` (workflows,
templates), to the release and publishing set-up (`RELEASING.md`, the
publishing parts of the Gradle build, Dockerfiles, the Helm chart's
templates), to dependencies and their versions, and to authentication,
credential handling, quota and billing code need a maintainer's agreement
on the issue before any code. A pull request that touches them unasked is
closed.

## Contributions made with AI tools

You may use AI tools to write a contribution. The rules are about who
answers for it:

- **A person is the author.** Someone has read every line of the change,
  understands it, has run the tests it claims to have run, and can explain
  any part of it in review. That person, not a tool, writes the replies in
  the review. Accounts that open pull requests or claim issues without a
  person doing this are blocked.
- **Say so.** State in the pull request which parts a tool wrote. Commits
  carry no tool attribution (`Co-Authored-By` trailers and the like):
  maintainers squash with their own message.
- **The same bar applies.** A change is judged on what it does. "The tool
  wrote it" explains nothing in a review, and a description that claims
  more than the code does (a test that was not run, a measurement that was
  not taken) is a reason to close the pull request and the ones after it.
- **Volume is not a contribution.** Several pull requests at once, or
  claims on many issues, from one account are treated as one request for
  attention, and the maintainers choose which, if any, to look at.

Maintainers may close any pull request without a detailed review.

## Development setup

```bash
docker compose up -d          # full local stack - see the Getting Started guide
cd aether-gateway
./gradlew test                # unit tests and the full-mode acceptance suite (needs Docker)
./gradlew test -x :gateway-acceptance-tests:test  # unit tests only
./gradlew integrationTest     # Testcontainers-backed integration tests (needs Docker)
./gradlew :gateway-acceptance-tests:test  # full Cucumber acceptance suite
```

The build runs on Java 25. `./gradlew check` also runs the starter's tests on Java 21 (`testJava21`); Gradle uses an installed JDK 21 or downloads one.

The benchmark experiments in `gateway-bench`, and the threshold sweep in `gateway-cache`, run as part of `integrationTest`. They write their CSV, Markdown and SVG output to each module's `build/bench-results/`, so a normal build leaves the committed files alone. `make bench` sets `AETHER_BENCH_RESULTS_DIR` so the experiments write to `benchmark/results/` instead; only commit those files when you mean to update the published numbers.

Full walkthrough: [Getting Started](https://ashish-codejourney.github.io/aether-gateway/docs/getting-started) / [Guides](https://ashish-codejourney.github.io/aether-gateway/docs/usage).

## How this codebase is organized

Hexagonal architecture, strictly enforced by ArchUnit tests (`gateway-core`'s
`CoreHasNoFrameworkDependenciesTest` and `ModuleDependencyDirectionTest`), not
just convention:

- **`gateway-core`** - domain model and ports. Depends on nothing but the JDK.
  If you find yourself importing Spring, Reactor, or Jackson here, stop - that
  belongs in an adapter.
- **`gateway-router`** - orchestration. Depends only on `gateway-core`.
- **Driven adapters** (`gateway-providers`, `gateway-cache`, `gateway-quota`,
  `gateway-registry`, `gateway-observability`) - implement `gateway-core`
  ports. Never depend on each other or on driving adapters.
- **Driving adapters** (`gateway-proxy`, `gateway-admin`) - thin: parse,
  validate, delegate to a use case, map the result back.

See [Module boundaries](https://ashish-codejourney.github.io/aether-gateway/docs/design/module-boundaries) and [ADR-001](https://ashish-codejourney.github.io/aether-gateway/docs/adr/hexagonal-module-layout) before adding a new module or moving code between existing ones.

## Java versions and published modules

Two Java baselines, recorded in [ADR-033](docs/adr/033-java-21-baseline-for-published-libraries.md):

- **Published libraries: Java 21.** The Spring Boot starter and every module
  published with it to Maven Central compile with `--release 21`, so
  applications on Java 21 can load them. In these modules, do not use a
  Java 22+ language feature or API (unnamed variables `_`, stream gatherers,
  `ScopedValue`, `StructuredTaskScope`, statements before `super(...)`) or
  any preview feature. The compiler rejects them; code that needs them
  belongs in a server module.
- **Server apps: Java 25.** `gateway-proxy`, `gateway-admin`,
  `gateway-registry`, `gateway-cli`, `mock-provider`, `gateway-bench` and the
  acceptance tests.

The list of published modules is the `publishedModules` map in
`aether-gateway/build.gradle.kts`. To publish a new module, add it to
`settings.gradle.kts` and add one entry to that map. That entry alone gives
it the Maven Central publication, the Java 21 compile target and
`verifyJava21Bytecode`, which is part of `check` and fails unless every
class in the module's jar is class-file major version 65 and no runtime
dependency needs a newer Java. A published module can only depend on other
published modules; Gradle fails the build otherwise.

If the new module's tests depend only on published modules, also add its
name to `modulesTestedOnLibraryJava` in the same file. Its tests are then
compiled for Java 21 too and run a second time on a Java 21 runtime by
`testJava21`.

```bash
./gradlew verifyJava21Bytecode testJava21
```

## Testing expectations

**Every change needs a failing test written first.** Not a project preference
- the actual practice this codebase was built with throughout, and PRs that
add production code with no corresponding test (or a test that was clearly
written after, to match the implementation) will be asked to add one.

- **Pure domain logic** (`gateway-core`): plain JUnit 5 + AssertJ, no Spring
  context, no database, no network. If your change requires spinning up
  infrastructure to unit test it, the logic under test probably belongs
  behind a port instead.
- **Adapters touching real infrastructure** (Postgres, Redis, a real HTTP
  server): integration tests using Testcontainers against the *real* thing,
  not a mock. This project has a specific, hard-earned aversion to mocking
  infrastructure in tests that are meant to prove infrastructure-facing code
  actually works - see the fail-closed Redis outage test in `gateway-quota`
  for the pattern (a real container is actually stopped mid-test).
- **End-to-end behavior**: Cucumber scenarios in `gateway-acceptance-tests`,
  run as real HTTP calls against the actual built jars as separate OS
  processes - never against gateway internals directly.
- New provider adapters (see `gateway-providers`) run against the shared
  `ProviderAdapterContractTest` suite, using a local `MockWebServer` with
  that provider's real recorded wire format, not a hand-rolled fake.

Run the full suite before opening a PR:

```bash
cd aether-gateway
./gradlew test integrationTest
./gradlew :gateway-acceptance-tests:test
./gradlew :gateway-acceptance-tests:acceptanceTestLite   # the same suite against lite mode (ADR-010)
```

A change to a port that has an in-memory lite-mode adapter (see
[lite mode](https://ashish-codejourney.github.io/aether-gateway/docs/design/lite-mode))
goes into that port's contract test suite, so the Postgres/Redis adapter
and the in-memory one keep the same behaviour.

A change to what a provider supports (a new feature, a new refusal, a new
provider type) must update the provider support matrix in both `README.md`
and [`docs/guides/providers.md`](docs/guides/providers.md#provider-support-matrix) in the same PR.
`ProviderSupportMatrixTest` in `gateway-providers` checks the probed cells
(forced tool choice, structured output, reasoning, attachments, embeddings,
token counting) against the adapters, and a new provider type needs a row and
an entry in that test.

Every feature and provider type carries a maturity label (Stable, Beta or
Experimental), defined with its evidence in
[`docs/guides/feature-status.md`](docs/guides/feature-status.md). A new feature
or provider type gets a row there, and a label changes in the same PR as the
evidence for it: on that page, in both provider matrices and in the README's
feature list. `ProviderSupportMatrixTest` fails if the three provider tables
disagree, or if a provider type is marked Stable without a live test.

## Code style

- No comments explaining *what* code does - names should already make that
  clear. A comment is for the *why*: a non-obvious constraint, a workaround
  for a specific bug, something that would genuinely surprise a reader.
- Small, pure functions where the logic allows it; immutable data.
- Don't add abstractions, configuration flags, or "just in case" flexibility
  for a scenario the change doesn't actually need yet.

## Docs site

`docs-site/` is Astro + Starlight, pointed directly at the real `docs/` folder (no
duplicated content) plus a real, non-templated homepage
(`docs-site/src/pages/index.astro`). If you change something under `docs/adr/`,
`docs/design/`, `docs/guides/`, or `docs/getting-started.md`, check it builds:

```bash
cd docs-site
npm install
npm run build
```

## CI reliability

A pull request should fail only for something it changed. What CI downloads
is cached, retried, or both:

| What | Cached as | To discard the cache |
| --- | --- | --- |
| Gradle distribution, plugins and dependencies in jobs | `gradle/actions/setup-gradle` (`gradle-*` entries, written by trunk, read by pull requests) | `gh cache list`, then `gh cache delete <key>` |
| The same inside image builds | the `deps` stage of each Dockerfile, part of the `type=gha` layer cache; only Gradle build files invalidate it | `gh cache delete` the `buildkit-*` and `index-*` entries, or build with `--no-cache` |
| Embedding model and tokenizer, for tests that run outside a container | `models-v1-<name>-<os>-<hash>`: `embedding-model.lock`, version catalog, `EmbeddingGenerator`, the model comparison test | raise `v1` in `.github/actions/model-cache/action.yml` |
| The same two files inside the full-mode image | the `embedding-model` stage of `gateway-proxy/Dockerfile`, part of the `type=gha` layer cache; only `embedding-model.lock` and `fetch-embedding-model.sh` invalidate it | as for the `deps` stage |
| Kubernetes schemas (chart validation) | `kubeconform-schemas-v1-<hash of chart-validate.sh>` | raise `v1` in `.github/workflows/chart.yml` |
| Ollama models (nightly live run) | `ollama-<version>-models-<tags>` | change a tag, or delete the entry |
| npm and pip packages | `setup-node` and `setup-python`, keyed on lockfile or requirements | `gh cache delete` |

Retries are for transport failures only (I/O errors, timeouts, 408, 429,
5xx) and are bounded:

- Gradle repositories: the `systemProp.` settings in `gradle.properties`.
- Model and tokenizer downloads: `RetryingModelResource` (in the gateway)
  and `fetch-embedding-model.sh` (in the image build) retry and name the
  URL when they give up; a 4xx fails at once. A file that fails its
  checksum is never retried.
- Commands that download (dependency resolution in images, `docker compose
  pull`, `ollama pull`): `aether-gateway/gradle/retry-transport.sh`. It also
  retries Gradle's "plugin ... was not found". Never wrap tests in it.
- Single files fetched in workflows: `curl --retry`.

Not cached by us, because their tools already retry or cache: Testcontainers
images (Testcontainers retries pulls), image base layers (BuildKit), Helm,
kind and Trivy (their actions).

Every job has a `timeout-minutes`, about three times its slowest green run
and never under five minutes, and the steps that wait for the network (image
builds and pulls, the model download, the kind cluster, npm and pip) have a
shorter one of their own. A new job gets one too. When a job gets slower for
a good reason, raise its limit in the same pull request.

When a job fails for an infrastructure reason, read the log for the URL that
failed before re-running it. A re-run is fine for an outage; if the download
is neither cached nor retried, that is a bug to fix here.

## Commit messages and PRs

- Focus on *why*, not just *what* - the diff already shows what changed.
- Keep PRs scoped to one coherent change. If you're fixing something
  unrelated along the way, split it into its own PR.
- CI (`.github/workflows/ci.yml`) runs unit, integration, and acceptance
  tests, plus an image build/scan and a Compose smoke test - all of it needs
  to pass before merge.

Releases are cut from `trunk` by maintainers; the steps are in [RELEASING.md](RELEASING.md).

## Reporting a bug

Open an issue with: what you expected, what actually happened, and the
smallest reproduction you can manage (a `curl` command against a fresh
`docker compose up` is usually enough). For a security vulnerability, see
[`SECURITY.md`](SECURITY.md) instead - please don't open a public issue for
those.
