# Releasing Aether Gateway

A release is a `v*` tag on `trunk`. Pushing the tag makes CI build, test and publish the Docker images. The GitHub release notes are written by hand.

## What a tag publishes

The `push-images` job in `.github/workflows/ci.yml` runs on every `v*` tag and every push to `trunk`. It waits for the whole chain to pass: unit, integration and both acceptance suites, then the image build and scan, then the Compose and lite smoke tests. For a tag `vX.Y.Z` it pushes, for `aether-gateway-proxy` (full and lite) and `aether-mock-provider` (full only):

| Image | Tags |
|---|---|
| Full | `X.Y.Z`, `X.Y`, `latest`, and the commit SHA |
| Lite (gateway only) | `X.Y.Z-lite`, `X.Y-lite`, `lite`, and the commit SHA with `-lite` |

The `cli-release` job, which runs on `v*` tags after the same chain, attaches the CLI to the GitHub release: `aether-cli-X.Y.Z.tar.gz` (launcher, jar, LICENSE, README) and `aether-cli-X.Y.Z.tar.gz.sha256`. If the release already exists (step 6 ran before the job finished), it uploads to it, replacing assets of the same name. If not, it creates a **draft** release for the tag with the assets attached; edit that draft with the real title and notes and publish it (`gh release edit vX.Y.Z --title ... --notes-file ... --draft=false`) instead of running `gh release create`.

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
   - Commit this to `trunk` through a PR before tagging.
4. **Write the release notes.** Draft them in a file, using the v1.2.0 and v1.3.0 releases as examples. Sections:
   - **Highlights:** the few changes worth a paragraph each.
   - **Also new:** smaller features, one bullet each.
   - **Fixes:** bugs fixed, and what users would have seen.
   - **Upgrade notes:** new database migrations (Flyway applies them on startup; say whether they are additive), changed defaults, renamed settings and anything that needs action.
   - **Known limitations:** what is incomplete or untested, said plainly.

   List the changes since the last release with:
   ```bash
   git log --oneline "$(git tag --sort=-v:refname | head -1)"..trunk
   ```
5. **Tag and push.** Use an annotated tag whose message is the release title:
   ```bash
   git checkout trunk && git pull --ff-only
   git tag -a vX.Y.Z -m "vX.Y.Z: <short summary of the highlights>"
   git push origin vX.Y.Z
   ```
6. **Create the GitHub release.**
   ```bash
   gh release create vX.Y.Z --title "vX.Y.Z: <same title>" --notes-file <notes file> --verify-tag
   ```
7. **Watch the tag's CI run until it passes.** It runs the full test suite again before publishing.
   ```bash
   gh run list --branch vX.Y.Z --limit 1
   gh run watch <run id> --exit-status
   ```
8. **Check the published images.**
   ```bash
   docker pull ashishvaghelaa/aether-gateway-proxy:X.Y.Z
   docker run --rm -p 8080:8080 -e AETHER_LITE_BOOTSTRAP_API_KEY=aeth_check ashishvaghelaa/aether-gateway-proxy:lite
   ```
   Send the README quickstart request to the lite container and expect `Echo: hello`. Check the CLI in the image with `docker exec <container> aether --version`: it must print `aether X.Y.Z`, the release version. Unpack the release tarball and check its `aether --version` prints the same. Also check that the release lists `aether-cli-X.Y.Z.tar.gz` and its `.sha256` (`gh release view vX.Y.Z`).

## If the tag's CI run fails

No images are published, because `push-images` only runs after every earlier job passes. Fix the problem on `trunk` through a PR, then move the tag to the fixed commit:

```bash
git tag -d vX.Y.Z && git push origin :refs/tags/vX.Y.Z
git tag -a vX.Y.Z -m "<title>" && git push origin vX.Y.Z
```

Only do this if no images were published for that tag. Once a version's images are on Docker Hub, release the fix as the next patch version instead.
