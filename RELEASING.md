# Releasing Aether Gateway

A release is a `v*` tag on `trunk`. Pushing the tag makes CI build, test and publish the Docker images. The GitHub release notes are written by hand.

## What a tag publishes

The `push-images` job in `.github/workflows/ci.yml` runs on every `v*` tag and every push to `trunk`. It waits for the whole chain to pass: unit, integration and both acceptance suites, then the image build and scan, then the Compose and lite smoke tests. For a tag `vX.Y.Z` it pushes, for `aether-gateway-proxy` (full and lite) and `aether-mock-provider` (full only):

| Image | Tags |
|---|---|
| Full | `X.Y.Z`, `X.Y`, `latest`, and the commit SHA |
| Lite (gateway only) | `X.Y.Z-lite`, `X.Y-lite`, `lite`, and the commit SHA with `-lite` |

The `cli-release` job, which runs on `v*` tags after the same chain, attaches the CLI to the GitHub release: `aether-cli-X.Y.Z.tar.gz` (launcher, jar, LICENSE, README) and `aether-cli-X.Y.Z.tar.gz.sha256`. If the release already exists (step 7 ran before the job finished), it uploads to it, replacing assets of the same name. If not, it creates a **draft** release for the tag with the assets attached; edit that draft with the real title and notes and publish it (`gh release edit vX.Y.Z --title ... --notes-file ... --draft=false`) instead of running `gh release create`.

The `maven-release` job, which runs on `v*` tags after the same chain, publishes the Spring Boot starter to Maven Central as `io.github.ashish-codejourney:aether-spring-boot-starter:X.Y.Z`, the TestKit as `io.github.ashish-codejourney:aether-testkit:X.Y.Z`, its Spring test support as `io.github.ashish-codejourney:aether-testkit-spring:X.Y.Z` and the Spring AI module as `io.github.ashish-codejourney:aether-spring-ai:X.Y.Z`, together with the internal modules they depend on (`aether-gateway-core`, `-router`, `-providers`, `-cache`, `-quota`, `-observability`, `-sqlite`). It runs `./gradlew publishAndReleaseToMavenCentral`, which takes the version from the tag, signs every artifact, uploads to the Central Portal and releases the deployment once it validates. Every publish task first runs `verifyJava21Bytecode`, so nothing is uploaded unless every class in the published jars is Java 21 bytecode (ADR-033). It is independent of `push-images`: if it fails, the images are still published. It fails with an error, rather than skipping, when any of these repository secrets is missing:

| Secret | Value |
|---|---|
| `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD` | Central Portal user token (central.sonatype.com, **View Account**, **Generate User Token**) |
| `SIGNING_KEY` | ASCII-armoured GPG private key (`gpg --armor --export-secret-keys <KEY_ID>`), whose public key is on a public keyserver |
| `SIGNING_KEY_PASSWORD` | Passphrase of that key |

**A version published to Maven Central can never be deleted or replaced.** A broken release is fixed by publishing the next patch version.

Pushes to `trunk` publish `edge` and `edge-lite` instead. Docker Hub credentials come from the `DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` repository secrets.

## Checklist

1. **`trunk` is green.** The latest CI run on `trunk` passed:
   ```bash
   gh run list --branch trunk --limit 3
   ```
2. **Choose the version.** Follow semver:
   - **Patch** (`X.Y.Z+1`): fixes only.
   - **Minor** (`X.Y+1.0`): new features. Existing configs, clients and data keep working.
   - **Major** (`X+1.0.0`): anything that breaks a config file, an API response, an environment variable or stored data.

   Find the previous version with `git tag --sort=-v:refname | head -1`.
3. **Update the Kubernetes manifests.**
   - Pin the images in `k8s/03-mock-provider.yaml` and `k8s/10-gateway-deployment.yaml` to the new version.
   - Sync the cost model embedded in `k8s/04-configmap.yaml` with `aether-gateway/cost-model.yaml`, keeping the provider names that the manifest's own `routing.yaml` uses.
   - In `charts/aether-gateway/Chart.yaml`, set `appVersion` to the new version and raise the chart's own `version` (the chart follows semver separately: a patch for an `appVersion` bump alone, a minor for new values, a major when a value is renamed or removed). Copy `aether-gateway/cost-model.yaml` to `charts/aether-gateway/files/cost-model.yaml`, and update the versions in the chart's `README.md` and `docs/guides/deploying.md`.
   - Commit this to `trunk` through a PR before tagging, together with step 4.
4. **Update the documentation.** In the same PR:
   - Set the new version in the dependency snippets: `README.md`, `docs/spring-boot-starter.md` (Gradle and Maven) and the TestKit and Spring AI guides (`docs/guides/testkit-quickstart.md`, `testkit.md`, `testkit-spring.md`, `spring-ai.md`).
   - Set the image tags in `docs/guides/deploying.md` and `docs/guides/production.md`.
   - Rewrite what calls something unreleased. Look in the docs, the landing page (`docs-site/src/pages/index.astro`), the chart and the sample:
     ```bash
     git grep -n -i 'not yet released\|unreleased\|SNAPSHOT\|publishToMavenLocal\|next release\|release after\|:edge\|`edge' -- README.md docs docs-site/src charts k8s examples
     ```
     Also search for the previous version number and judge each hit: history ("added in X.Y.Z") stays.
   - An artifact published to Maven Central for the first time needs its coordinates in the README and its guide, its maturity label checked on `docs/guides/feature-status.md`, and a place in the list under "What a tag publishes". `aether-testkit`, `aether-testkit-spring` and `aether-spring-ai` were first published with 1.7.0, as Experimental.
   - Update "Rolling back" in `docs/guides/production.md` for this release: check the new migrations, the lite-mode SQLite schema and the Redis keys.
   - Check the status table in `docs/guides/live-verification.md` against the last nightly runs (`gh run list --workflow live-providers.yml`).
5. **Write the release notes.** Draft them in a file, using the v1.2.0 and v1.3.0 releases as examples. Sections:
   - **Highlights:** the few changes worth a paragraph each.
   - **Also new:** smaller features, one bullet each.
   - **Fixes:** bugs fixed, and what users would have seen.
   - **Upgrade notes:** new database migrations (Flyway applies them on startup; say whether they are additive), changed defaults, renamed settings and anything that needs action.
   - **Known limitations:** what is incomplete or untested, said plainly.

   List the changes since the last release with:
   ```bash
   git log --oneline "$(git tag --sort=-v:refname | head -1)"..trunk
   ```
6. **Tag and push.** Use an annotated tag whose message is the release title:
   ```bash
   git checkout trunk && git pull --ff-only
   git tag -a vX.Y.Z -m "vX.Y.Z: <short summary of the highlights>"
   git push origin vX.Y.Z
   ```
7. **Create the GitHub release.**
   ```bash
   gh release create vX.Y.Z --title "vX.Y.Z: <same title>" --notes-file <notes file> --verify-tag
   ```
8. **Watch the tag's CI run until it passes.** It runs the full test suite again before publishing.
   ```bash
   gh run list --branch vX.Y.Z --limit 1
   gh run watch <run id> --exit-status
   ```
9. **Check the published images.**
   ```bash
   docker pull ashishvaghelaa/aether-gateway-proxy:X.Y.Z
   docker run --rm -p 8080:8080 -e AETHER_LITE_BOOTSTRAP_API_KEY=aeth_check ashishvaghelaa/aether-gateway-proxy:lite
   ```
   Send the README quickstart request to the lite container and expect `Echo: hello`. Check the CLI in the image with `docker exec <container> aether --version`: it must print `aether X.Y.Z`, the release version. Unpack the release tarball and check its `aether --version` prints the same. Also check that the release lists `aether-cli-X.Y.Z.tar.gz` and its `.sha256` (`gh release view vX.Y.Z`).

10. **Check Maven Central.** In the `maven-release` job log, confirm the deployment was released. Then check the Central Portal: the deployment shows as **Published** under **Deployments** on https://central.sonatype.com, and within about 30 minutes https://central.sonatype.com/artifact/io.github.ashish-codejourney/aether-spring-boot-starter lists `X.Y.Z`. If the job failed on missing secrets or a signing error, fix that and re-run only that job (`gh run rerun <run id> --job <job id>`); nothing was published.

11. **Point the sample at the release.** Once the version is on Maven Central, set `aetherVersion` in `examples/support-assistant/gradle.properties` to `X.Y.Z` through a PR, and update the "Requirements" section of its README, which says how to build the libraries locally while no release fits. CI keeps testing the sample against the commit's own libraries whatever that file says.

## If the tag's CI run fails

No images or Maven Central artifacts are published, because `push-images` and `maven-release` only run after every earlier job passes. Fix the problem on `trunk` through a PR, then move the tag to the fixed commit:

```bash
git tag -d vX.Y.Z && git push origin :refs/tags/vX.Y.Z
git tag -a vX.Y.Z -m "<title>" && git push origin vX.Y.Z
```

Only do this if no images and no Maven Central artifacts were published for that tag. Once a version's images are on Docker Hub or its artifacts are on Maven Central, release the fix as the next patch version instead.
